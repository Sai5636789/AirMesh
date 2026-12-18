package com.airmesh.benchmark

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferState
import com.airmesh.core.network.PeerConnection
import com.airmesh.core.network.ProtocolMessage
import com.airmesh.core.network.StreamPeerConnection
import com.airmesh.core.transfer.DirectoryIncomingFileStore
import com.airmesh.core.transfer.FileTransferEngine
import com.airmesh.core.transfer.PreparedOutgoingFile
import com.airmesh.core.transfer.Sha256
import com.airmesh.core.transfer.TransferConfig
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Reproducible transfer benchmark over in-memory pipes: the real protocol
 * codec, chunking, negotiation, streaming I/O and SHA-256 verification run
 * end to end; only the socket is replaced. Results therefore measure
 * engine + protocol + disk cost on the host JVM. They are NOT Wi-Fi Direct
 * throughput and must never be reported as such (see docs/benchmarking.md).
 *
 * Run on a normal machine:
 *   ./gradlew testDebugUnitTest --tests '*Benchmark*'  (compile only), or
 * execute this main class from the test classpath. Sizes/chunk sizes can be
 * overridden with -Dairmesh.bench.sizesMb=1,10 -Dairmesh.bench.chunksKiB=16,64,256
 * Chunk sizes above 256 KiB are rejected by the protocol's bounded-frame
 * design (AirMeshProtocol.MAX_CHUNK_SIZE), so 1 MiB is intentionally absent.
 */
object TransferBenchmark {

    private val dispatchers = DispatcherProvider(
        io = Dispatchers.IO, default = Dispatchers.Default, main = Dispatchers.IO,
    )
    private val engine = FileTransferEngine(
        dispatchers = dispatchers,
        config = TransferConfig(offerTimeoutMillis = 30_000, idleTimeoutMillis = 30_000),
    )

    data class Result(
        val sizeBytes: Long,
        val chunkBytes: Int,
        val prepMillis: Long,
        val transferMillis: Long,
        val integrityMillis: Long,
        val heapDeltaBytes: Long,
        val verified: Boolean,
    ) {
        val throughputMbPerSec: Double
            get() = if (transferMillis == 0L) 0.0
            else sizeBytes / (transferMillis / 1000.0) / 1_000_000.0
    }

    private fun pump(connection: PeerConnection): Channel<ProtocolMessage> {
        val channel = Channel<ProtocolMessage>(16)
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                while (true) {
                    val message = connection.receive() ?: break
                    channel.send(message)
                }
            } catch (e: Exception) {
                // Closed or protocol error: inbox closes below.
            } finally {
                channel.close()
            }
        }
        return channel
    }

    /** Deterministic pseudo-random source file, written by streaming. */
    private fun sourceFile(sizeBytes: Long, seed: Int): File {
        val file = Files.createTempFile("airmesh-bench-src", ".bin").toFile()
        val random = Random(seed)
        val buffer = ByteArray(64 * 1024)
        var remaining = sizeBytes
        FileOutputStream(file).use { out ->
            while (remaining > 0) {
                random.nextBytes(buffer)
                val n = minOf(buffer.size.toLong(), remaining).toInt()
                out.write(buffer, 0, n)
                remaining -= n
            }
        }
        return file
    }

    fun runOnce(sizeBytes: Long, chunkBytes: Int, seed: Int = 42): Result = runBlocking {
        val source = sourceFile(sizeBytes, seed)
        val root = Files.createTempDirectory("airmesh-bench-recv").toFile()
        try {
            val prepStart = System.nanoTime()
            val digest = Sha256.ofStream(FileInputStream(source))
            val prepMillis = (System.nanoTime() - prepStart) / 1_000_000

            val sessionId = UUID.randomUUID()
            val aToB = PipedInputStream(256 * 1024)
            val bToA = PipedInputStream(256 * 1024)
            val a: PeerConnection = StreamPeerConnection(
                bToA, PipedOutputStream(aToB), sessionId, dispatchers, remoteAddress = "bench-b",
            )
            val b: PeerConnection = StreamPeerConnection(
                aToB, PipedOutputStream(bToA), sessionId, dispatchers, remoteAddress = "bench-a",
            )
            val inboxA = pump(a)
            val inboxB = pump(b)
            val prepared = PreparedOutgoingFile(
                metadata = FileMetadata(
                    fileId = UUID.randomUUID().toString(),
                    fileName = "bench.bin",
                    mimeType = "application/octet-stream",
                    fileSize = sizeBytes,
                    sha256 = digest,
                    chunkSize = chunkBytes,
                ),
                openStream = { FileInputStream(source) },
            )
            System.gc()
            val heapBefore = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            val start = System.nanoTime()
            val sender = async { engine.send(a, inboxA, UUID.randomUUID(), listOf(prepared)) }
            val offer = withTimeout(30_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
            val receiver = async {
                engine.receive(b, inboxB, offer, DirectoryIncomingFileStore(root))
            }
            val sendResult = withTimeout(300_000) { sender.await() }
            val receiveResult = withTimeout(300_000) { receiver.await() }
            val transferMillis = (System.nanoTime() - start) / 1_000_000
            val heapAfter = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }
            a.close(); b.close()

            val received = File(root, "bench.bin")
            val integrityStart = System.nanoTime()
            val receivedDigest = Sha256.ofStream(FileInputStream(received))
            val integrityMillis = (System.nanoTime() - integrityStart) / 1_000_000
            val verified = sendResult.state == TransferState.COMPLETED &&
                receiveResult.state == TransferState.COMPLETED &&
                receiveResult.integrityStatus == IntegrityStatus.VERIFIED &&
                received.length() == sizeBytes && receivedDigest == digest
            Result(
                sizeBytes, chunkBytes, prepMillis, transferMillis,
                integrityMillis, heapAfter - heapBefore, verified,
            )
        } finally {
            source.delete()
            root.deleteRecursively()
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val sizesMb = (System.getProperty("airmesh.bench.sizesMb") ?: "1,10,50,100")
            .split(",").map { it.trim().toLong() }
        val chunksKiB = (System.getProperty("airmesh.bench.chunksKiB") ?: "16,64,256")
            .split(",").map { it.trim().toInt() }
        println("AirMesh transfer benchmark — in-memory pipes, host JVM (NOT Wi-Fi Direct)")
        println("java=${System.getProperty("java.version")} os=${System.getProperty("os.name")} " +
            "${System.getProperty("os.arch")} cores=${Runtime.getRuntime().availableProcessors()}")
        println("sizeMB,chunkKiB,prepMs,transferMs,throughputMBps,integrityMs,heapDeltaMB,verified")
        // Warm-up so JIT compilation is not charged to the first cell.
        runOnce(1_000_000, 64 * 1024, seed = 7)
        for (sizeMb in sizesMb) {
            for (chunkKiB in chunksKiB) {
                val r = runOnce(sizeMb * 1_000_000, chunkKiB * 1024)
                println(
                    "$sizeMb,$chunkKiB,${r.prepMillis},${r.transferMillis}," +
                        "%.1f".format(r.throughputMbPerSec) +
                        ",${r.integrityMillis},%.1f".format(r.heapDeltaBytes / 1_000_000.0) +
                        ",${r.verified}",
                )
                check(r.verified) { "benchmark transfer failed verification" }
            }
        }
    }
}
