package com.airmesh.core.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferProgress
import com.airmesh.core.model.TransferState
import com.airmesh.core.network.PeerConnection
import com.airmesh.core.network.ProtocolFileMetadata
import com.airmesh.core.network.ProtocolMessage
import com.airmesh.core.network.StreamPeerConnection
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Engine verification over real framed bytes on in-memory pipes: the actual
 * protocol codec, chunking, negotiation and digest checks run end to end;
 * only the socket is replaced (sandbox TCP interception blocks loopback
 * clients in the build VM; the socket variant lives in LoopbackTransferTest).
 */
class FileTransferEngineTest {

    private val dispatchers = DispatcherProvider(
        io = Dispatchers.IO, default = Dispatchers.Default, main = Dispatchers.IO,
    )
    private val engine = FileTransferEngine(
        dispatchers = dispatchers,
        config = TransferConfig(offerTimeoutMillis = 10_000, idleTimeoutMillis = 10_000),
    )

    private class PipePair(val sessionId: UUID, dispatchers: DispatcherProvider) {
        private val aToB = PipedInputStream(PIPE_BUFFER)
        private val bToA = PipedInputStream(PIPE_BUFFER)
        val a: PeerConnection = StreamPeerConnection(
            bToA, PipedOutputStream(aToB), sessionId, dispatchers, remoteAddress = "pipe-b",
        )
        val b: PeerConnection = StreamPeerConnection(
            aToB, PipedOutputStream(bToA), sessionId, dispatchers, remoteAddress = "pipe-a",
        )

        companion object { const val PIPE_BUFFER = 256 * 1024 }
    }

    private fun pump(connection: PeerConnection): Channel<ProtocolMessage> {
        val channel = Channel<ProtocolMessage>(16)
        // Independent scope: a pump blocked on a full inbox must not
        // deadlock the test's runBlocking.
        CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob()).launch {
            try {
                while (true) {
                    val message = connection.receive() ?: break
                    channel.send(message)
                }
            } catch (e: Exception) {
                // Connection closed or protocol error: inbox closes below.
            } finally {
                channel.close()
            }
        }
        return channel
    }

    private fun preparedFile(name: String, data: ByteArray, chunkSize: Int = 64 * 1024) =
        PreparedOutgoingFile(
            metadata = FileMetadata(
                fileId = UUID.randomUUID().toString(),
                fileName = name,
                mimeType = "application/octet-stream",
                fileSize = data.size.toLong(),
                sha256 = Sha256.ofBytes(data),
                chunkSize = chunkSize,
            ),
            openStream = { ByteArrayInputStream(data) },
        )

    private fun receiveRoot(): File =
        Files.createTempDirectory("airmesh-engine-test").toFile()

    private class RecordingListener : FileTransferEngine.Listener {
        val states = CopyOnWriteArrayList<TransferState>()
        val progress = CopyOnWriteArrayList<TransferProgress>()
        val completedFiles = CopyOnWriteArrayList<Pair<FileMetadata, String?>>()
        override fun onState(transferId: UUID, state: TransferState) { states += state }
        override fun onProgress(
            transferId: UUID,
            progress: TransferProgress,
            currentFile: FileMetadata?,
        ) { this.progress += progress }
        override fun onFileCompleted(
            transferId: UUID,
            file: FileMetadata,
            savedUri: String?,
            integrity: IntegrityStatus,
        ) { completedFiles += file to savedUri }
    }

    @Test
    fun `empty small and multi-chunk files transfer with verified integrity`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val pipes = PipePair(sessionId, dispatchers)
        val inboxA = pump(pipes.a)
        val inboxB = pump(pipes.b)
        val root = receiveRoot()
        val store = DirectoryIncomingFileStore(root)
        val transferId = UUID.randomUUID()
        val random = Random(42)
        val files = listOf(
            preparedFile("empty.bin", ByteArray(0)),
            preparedFile("small.txt", "hello airmesh".toByteArray()),
            preparedFile("large.bin", random.nextBytes(300 * 1024)),
        )
        val senderListener = RecordingListener()
        val receiverListener = RecordingListener()

        val sender = async {
            engine.send(pipes.a, inboxA, transferId, files, senderListener)
        }
        val offer = withTimeout(5_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
        assertEquals(3, offer.files.size)
        val receiver = async {
            engine.receive(pipes.b, inboxB, offer, store, receiverListener)
        }

        val sendResult = withTimeout(15_000) { sender.await() }
        val receiveResult = withTimeout(15_000) { receiver.await() }
        assertEquals(TransferState.COMPLETED, sendResult.state)
        assertEquals(IntegrityStatus.VERIFIED, sendResult.integrityStatus)
        assertEquals(TransferState.COMPLETED, receiveResult.state)
        assertEquals(IntegrityStatus.VERIFIED, receiveResult.integrityStatus)

        assertEquals(0L, File(root, "empty.bin").length())
        assertEquals("hello airmesh", File(root, "small.txt").readText())
        assertEquals(300L * 1024, File(root, "large.bin").length())
        assertEquals(
            files[2].metadata.sha256,
            Sha256.ofStream(File(root, "large.bin").inputStream()),
        )
        // Real progress reached the real total on both sides.
        val total = files.sumOf { it.metadata.fileSize }
        assertEquals(total, senderListener.progress.last().bytesTransferred)
        assertEquals(total, receiverListener.progress.last().bytesTransferred)
        assertEquals(3, receiverListener.completedFiles.size)
        pipes.a.close(); pipes.b.close()
        Unit
    }

    @Test
    fun `rejected offer moves no payload`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val pipes = PipePair(sessionId, dispatchers)
        val inboxA = pump(pipes.a)
        val inboxB = pump(pipes.b)
        val transferId = UUID.randomUUID()
        val sender = async {
            engine.send(
                pipes.a, inboxA, transferId,
                listOf(preparedFile("secret.bin", ByteArray(10_000) { 1 })),
            )
        }
        val offer = withTimeout(5_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
        pipes.b.send(
            ProtocolMessage.TransferReject(sessionId, offer.transferId, "Not now.")
        )
        val result = withTimeout(5_000) { sender.await() }
        assertEquals(TransferState.REJECTED, result.state)
        // Nothing else arrives: no metadata, no chunks.
        val extra = withTimeoutOrNull(500) { inboxB.receive() }
        assertNull("payload arrived after rejection: $extra", extra)
        pipes.a.close(); pipes.b.close()
        Unit
    }

    @Test
    fun `receiver cancellation stops the sender and publishes nothing`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val pipes = PipePair(sessionId, dispatchers)
        val inboxA = pump(pipes.a)
        val inboxB = pump(pipes.b)
        val root = receiveRoot()
        // Slow sink so cancellation lands mid-transfer deterministically.
        val slowStore = object : IncomingFileStore by DirectoryIncomingFileStore(root) {
            private val delegate = DirectoryIncomingFileStore(root)
            override fun beginFile(transferId: String, metadata: FileMetadata): OutputStream {
                val raw = delegate.beginFile(transferId, metadata)
                return object : FilterOutputStream(raw) {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        Thread.sleep(5)
                        super.write(b, off, len)
                    }
                }
            }
            override fun completeFile(transferId: String, metadata: FileMetadata) =
                delegate.completeFile(transferId, metadata)
            override fun discardFile(transferId: String, metadata: FileMetadata) =
                delegate.discardFile(transferId, metadata)
            override fun discardTransfer(transferId: String) =
                delegate.discardTransfer(transferId)
            override fun availableBytes(): Long = delegate.availableBytes()
        }
        val transferId = UUID.randomUUID()
        val data = Random(7).nextBytes(4 * 1024 * 1024)
        val receiverListener = RecordingListener()
        val sender = async {
            engine.send(pipes.a, inboxA, transferId, listOf(preparedFile("big.bin", data)))
        }
        val offer = withTimeout(5_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
        val receiver = async {
            engine.receive(pipes.b, inboxB, offer, slowStore, receiverListener)
        }
        // Wait until bytes are actually flowing, then cancel as the user would.
        withTimeout(10_000) {
            while (receiverListener.progress.none { it.bytesTransferred > 0 }) delay(20)
        }
        receiver.cancel()
        val sendResult = withTimeout(15_000) { sender.await() }
        assertEquals("sender error: ${sendResult.error?.message}", TransferState.CANCELLED, sendResult.state)
        assertTrue(receiver.isCancelled)
        assertFalse(File(root, "big.bin").exists())
        val leftovers = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue("temporary data left behind: $leftovers", leftovers.isEmpty())
        pipes.a.close(); pipes.b.close()
        Unit
    }

    @Test
    fun `corrupted payload fails integrity on both sides and is not saved`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val pipes = PipePair(sessionId, dispatchers)
        val inboxB = pump(pipes.b)
        val root = receiveRoot()
        val store = DirectoryIncomingFileStore(root)
        // Sender-side wrapper that flips one payload byte in flight.
        val corrupting = object : PeerConnection by pipes.a {
            private var corrupted = false
            override suspend fun send(message: ProtocolMessage) {
                if (message is ProtocolMessage.FileChunk && !corrupted && message.data.isNotEmpty()) {
                    corrupted = true
                    val mutated = message.data.copyOf()
                    mutated[0] = (mutated[0].toInt() xor 0xFF).toByte()
                    pipes.a.send(
                        ProtocolMessage.FileChunk(
                            message.sessionId, message.transferId,
                            message.fileId, message.offset, mutated,
                        )
                    )
                } else {
                    pipes.a.send(message)
                }
            }
        }
        val inboxA = pump(pipes.a)
        val transferId = UUID.randomUUID()
        val data = Random(3).nextBytes(100_000)
        val sender = async {
            engine.send(corrupting, inboxA, transferId, listOf(preparedFile("data.bin", data)))
        }
        val offer = withTimeout(5_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
        val receiver = async { engine.receive(pipes.b, inboxB, offer, store) }

        val receiveResult = withTimeout(15_000) { receiver.await() }
        val sendResult = withTimeout(15_000) { sender.await() }
        assertEquals(TransferState.FAILED, receiveResult.state)
        assertEquals(IntegrityStatus.FAILED, receiveResult.integrityStatus)
        assertEquals(TransferState.FAILED, sendResult.state)
        assertEquals(IntegrityStatus.FAILED, sendResult.integrityStatus)
        assertFalse(File(root, "data.bin").exists())
        pipes.a.close(); pipes.b.close()
        Unit
    }

    @Test
    fun `interrupted connection fails the receiver and cleans temporary data`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val pipes = PipePair(sessionId, dispatchers)
        val inboxB = pump(pipes.b)
        val root = receiveRoot()
        val store = DirectoryIncomingFileStore(root)
        val transferId = UUID.randomUUID()
        val data = Random(9).nextBytes(200_000)
        val file = preparedFile("partial.bin", data)
        val metadata = ProtocolFileMetadata.fromDomain(file.metadata)

        // Rogue sender: offer, wait for accept, send one chunk, vanish.
        pipes.a.send(
            ProtocolMessage.TransferOffer(sessionId, transferId, listOf(metadata), data.size.toLong())
        )
        val offer = withTimeout(5_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
        val receiver = async { engine.receive(pipes.b, inboxB, offer, store) }
        val accept = withTimeout(5_000) { pipes.a.receive() }
        assertTrue(accept is ProtocolMessage.TransferAccept)
        pipes.a.send(ProtocolMessage.FileMetadataMessage(sessionId, transferId, metadata))
        pipes.a.send(
            ProtocolMessage.FileChunk(
                sessionId, transferId, metadata.fileId, 0, data.copyOf(64 * 1024),
            )
        )
        pipes.a.close()

        val result = withTimeout(15_000) { receiver.await() }
        assertEquals(TransferState.FAILED, result.state)
        assertFalse(File(root, "partial.bin").exists())
        val leftovers = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue("temporary data left behind: $leftovers", leftovers.isEmpty())
        pipes.b.close()
        Unit
    }

    @Test
    fun `chunk with wrong offset is a protocol violation`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val pipes = PipePair(sessionId, dispatchers)
        val inboxB = pump(pipes.b)
        val root = receiveRoot()
        val store = DirectoryIncomingFileStore(root)
        val transferId = UUID.randomUUID()
        val data = Random(11).nextBytes(10_000)
        val metadata = ProtocolFileMetadata.fromDomain(preparedFile("offset.bin", data).metadata)

        pipes.a.send(
            ProtocolMessage.TransferOffer(sessionId, transferId, listOf(metadata), data.size.toLong())
        )
        val offer = withTimeout(5_000) { inboxB.receive() } as ProtocolMessage.TransferOffer
        val receiver = async { engine.receive(pipes.b, inboxB, offer, store) }
        withTimeout(5_000) { pipes.a.receive() } // accept
        pipes.a.send(ProtocolMessage.FileMetadataMessage(sessionId, transferId, metadata))
        pipes.a.send(
            ProtocolMessage.FileChunk(sessionId, transferId, metadata.fileId, 500, data)
        )
        val error = withTimeout(5_000) { pipes.a.receive() }
        assertTrue(error is ProtocolMessage.TransferErrorMessage)
        val result = withTimeout(5_000) { receiver.await() }
        assertEquals(TransferState.FAILED, result.state)
        assertFalse(File(root, "offset.bin").exists())
        pipes.a.close(); pipes.b.close()
        Unit
    }

    @Test
    fun `offer validation rejects oversize missing digest and insufficient storage`() {
        val sessionId = UUID.randomUUID()
        val root = receiveRoot()
        val store = DirectoryIncomingFileStore(root)
        fun offerOf(metadata: ProtocolFileMetadata) = ProtocolMessage.TransferOffer(
            sessionId, UUID.randomUUID(), listOf(metadata), metadata.fileSize,
        )
        val smallEngine = FileTransferEngine(
            dispatchers = dispatchers,
            config = TransferConfig(maxFileSizeBytes = 1_000),
        )
        val oversize = ProtocolFileMetadata(
            UUID.randomUUID(), "big.bin", "application/octet-stream", 5_000,
            Sha256.ofBytes(ByteArray(0)), 64 * 1024,
        )
        assertNotNull(smallEngine.validateOffer(offerOf(oversize), store))

        val noDigest = ProtocolFileMetadata(
            UUID.randomUUID(), "nodigest.bin", "application/octet-stream", 10,
            null, 64 * 1024,
        )
        assertNotNull(engine.validateOffer(offerOf(noDigest), store))

        val tinyStore = DirectoryIncomingFileStore(root) { 1_000L }
        val needsSpace = ProtocolFileMetadata(
            UUID.randomUUID(), "space.bin", "application/octet-stream", 500_000,
            Sha256.ofBytes(ByteArray(0)), 64 * 1024,
        )
        assertNotNull(engine.validateOffer(offerOf(needsSpace), tinyStore))

        val fine = ProtocolFileMetadata(
            UUID.randomUUID(), "fine.bin", "application/octet-stream", 10,
            Sha256.ofBytes(ByteArray(0)), 64 * 1024,
        )
        assertNull(engine.validateOffer(offerOf(fine), store))
    }
}
