package com.airmesh.data.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.network.PeerConnection
import com.airmesh.core.network.PeerHelloInfo
import com.airmesh.core.network.PeerServer
import com.airmesh.core.network.PeerTransport
import com.airmesh.core.network.ProtocolMessage
import com.airmesh.core.network.StreamPeerConnection
import com.airmesh.core.transfer.DirectoryIncomingFileStore
import com.airmesh.core.transfer.FileTransferEngine
import com.airmesh.core.transfer.Sha256
import com.airmesh.core.transfer.StreamOutgoingPreparer
import com.airmesh.data.network.PeerSessionManager
import com.airmesh.core.model.TrustedDevice
import com.airmesh.core.security.DeviceIdentityProvider
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.TrustedDeviceRepository
import com.airmesh.services.TransferServiceLauncher
import javax.net.ssl.KeyManager
import kotlinx.coroutines.flow.flowOf
import java.io.File
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coordinator behaviour: the authenticated-session gate, receiver consent,
 * and a full coordinator-to-coordinator transfer over in-memory pipes with
 * real protocol bytes.
 */
class TransferCoordinatorTest {

    private val dispatchers = DispatcherProvider(
        io = Dispatchers.IO, default = Dispatchers.Default, main = Dispatchers.IO,
    )

    private class FakeHistory : TransferHistoryRepository {
        val sessions = ConcurrentHashMap<String, TransferSession>()
        private val flow = MutableStateFlow<List<TransferSession>>(emptyList())
        private fun publish() { flow.value = sessions.values.toList() }
        override fun observeHistory(): Flow<List<TransferSession>> = flow
        override fun observeRecent(limit: Int): Flow<List<TransferSession>> =
            flow.map { it.take(limit) }
        override fun observeActive(): Flow<List<TransferSession>> =
            flow.map { list -> list.filter { !it.state.isTerminal } }
        override fun observeSession(transferId: String): Flow<TransferSession?> =
            flow.map { list -> list.firstOrNull { it.transferId == transferId } }
        override suspend fun recordSession(session: TransferSession) {
            sessions[session.transferId] = session; publish()
        }
        override suspend fun updateState(
            transferId: String, state: TransferState, errorMessage: String?,
        ) {
            sessions.computeIfPresent(transferId) { _, s ->
                s.copy(state = state, errorMessage = errorMessage ?: s.errorMessage)
            }; publish()
        }
        override suspend fun updateProgress(
            transferId: String, bytesTransferred: Long, totalBytes: Long,
        ) {
            sessions.computeIfPresent(transferId) { _, s ->
                s.copy(bytesTransferred = bytesTransferred, totalBytes = totalBytes)
            }; publish()
        }
        override suspend fun updateIntegrity(transferId: String, integrity: IntegrityStatus) {
            sessions.computeIfPresent(transferId) { _, s ->
                s.copy(integrityStatus = integrity)
            }; publish()
        }
        override suspend fun updateFileResult(
            transferId: String, fileId: String, bytesTransferred: Long,
            integrity: IntegrityStatus, savedUri: String?,
        ) = Unit
        override suspend fun recordAttempt(
            transferId: String, startedAtEpochMillis: Long, endedAtEpochMillis: Long?,
            resultState: TransferState?, errorMessage: String?,
        ) = Unit
        override suspend fun clearHistory() { sessions.clear(); publish() }
        override suspend fun failStaleActiveSessions() = Unit
    }

    private class FakeTrustedDevices : TrustedDeviceRepository {
        override fun observeTrustedDevices(): Flow<List<TrustedDevice>> = flowOf(emptyList())
        override suspend fun trustedDevices(): List<TrustedDevice> = emptyList()
        override suspend fun findByFingerprint(fingerprint: String): TrustedDevice? = null
        override suspend fun trust(device: TrustedDevice) = Unit
        override suspend fun removeTrust(fingerprint: String) = Unit
    }

    private class FakeIdentity : DeviceIdentityProvider {
        override fun fingerprint(): String = "0".repeat(64)
        override fun publicKeyEncoded(): ByteArray = byteArrayOf(1, 2, 3)
        override fun keyManagers(): Array<KeyManager> = emptyArray()
    }

    private object NoopLauncher : TransferServiceLauncher {
        override fun onTransferActive() = Unit
        override fun onTransferIdle() = Unit
    }

    private class UnusedTransport : PeerTransport {
        override suspend fun connect(host: String, port: Int, sessionId: UUID): PeerConnection =
            throw UnsupportedOperationException("not used in coordinator tests")
        override suspend fun listen(port: Int): PeerServer =
            throw UnsupportedOperationException("not used in coordinator tests")
    }

    private class Side(
        val coordinator: TransferCoordinator,
        val history: FakeHistory,
        val receiveRoot: File,
    )

    private fun side(sourceFiles: Map<String, File>): Side {
        val history = FakeHistory()
        val receiveRoot = Files.createTempDirectory("airmesh-coordinator-recv").toFile()
        val staging = Files.createTempDirectory("airmesh-coordinator-stage").toFile()
        val preparer = StreamOutgoingPreparer(staging, dispatchers = dispatchers) { file ->
            sourceFiles[file.fileName]?.inputStream()
        }
        val coordinator = TransferCoordinator(
            sessions = PeerSessionManager(UnusedTransport(), FakeTrustedDevices(), FakeIdentity(), dispatchers),
            history = history,
            preparer = preparer,
            store = DirectoryIncomingFileStore(receiveRoot),
            engine = FileTransferEngine(dispatchers = dispatchers),
            serviceLauncher = NoopLauncher,
            dispatchers = dispatchers,
        )
        return Side(coordinator, history, receiveRoot)
    }

    private fun pipePair(sessionId: UUID): Pair<PeerConnection, PeerConnection> {
        val aToB = PipedInputStream(256 * 1024)
        val bToA = PipedInputStream(256 * 1024)
        val a = StreamPeerConnection(bToA, PipedOutputStream(aToB), sessionId, dispatchers)
        val b = StreamPeerConnection(aToB, PipedOutputStream(bToA), sessionId, dispatchers)
        return a to b
    }

    /** Routes frames between the two coordinators like the session loop does. */
    private fun route(
        from: PeerConnection,
        to: TransferCoordinator,
    ) = CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob()).launch {
        try {
            while (true) {
                val message = from.receive() ?: break
                when (message) {
                    is ProtocolMessage.Ping ->
                        from.send(ProtocolMessage.Pong(from.sessionId, message.nonce))
                    is ProtocolMessage.Pong -> Unit
                    else -> to.onTransferMessage(message)
                }
            }
        } catch (e: Exception) {
            // Pipe closed at test end.
        }
    }

    private fun hello(name: String) = PeerHelloInfo(
        displayName = name,
        capabilities = listOf("protocol-1"),
        maxChunkSize = 256 * 1024,
        pairingRequired = false,
    )

    @Test
    fun `unauthenticated session refuses sends and rejects offers`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val (connA, connB) = pipePair(sessionId)
        val a = side(emptyMap())
        val b = side(emptyMap())
        a.coordinator.onSessionReady(connA, hello("Pixel"), authenticated = false, peerFingerprint = "a".repeat(64))
        b.coordinator.onSessionReady(connB, hello("Galaxy"), authenticated = false, peerFingerprint = "a".repeat(64))
        val routeB = route(connB, b.coordinator)
        val routeA = route(connA, a.coordinator)

        // Outgoing send refused honestly, nothing recorded as sent.
        val file = FileMetadata(
            fileId = UUID.randomUUID().toString(), fileName = "x.bin",
            mimeType = "application/octet-stream", fileSize = 10,
            sourceUri = "content://test/x.bin",
        )
        assertNull(a.coordinator.sendFiles(listOf(file)))
        assertTrue(
            a.coordinator.state.value.errorMessage?.contains("pairing", ignoreCase = true) == true
        )
        assertTrue(!a.coordinator.state.value.payloadAllowed)

        // Incoming offer auto-rejected, never surfaced for consent.
        val offer = ProtocolMessage.TransferOffer(
            sessionId = sessionId,
            transferId = UUID.randomUUID(),
            files = listOf(
                com.airmesh.core.network.ProtocolFileMetadata(
                    UUID.randomUUID(), "x.bin", "application/octet-stream", 10,
                    Sha256.ofBytes(ByteArray(0)), 64 * 1024,
                )
            ),
            totalBytes = 10,
        )
        b.coordinator.onTransferMessage(offer)
        assertNull(b.coordinator.state.value.incomingOffer)
        routeA.cancel(); routeB.cancel()
        connA.close(); connB.close()
        Unit
    }

    @Test
    fun `accepted transfer completes end to end with history on both sides`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val (connA, connB) = pipePair(sessionId)
        val sourceDir = Files.createTempDirectory("airmesh-coordinator-src").toFile()
        val data = Random(5).nextBytes(180_000)
        val source = File(sourceDir, "photo.bin").apply { writeBytes(data) }
        val a = side(mapOf("photo.bin" to source))
        val b = side(emptyMap())
        a.coordinator.onSessionReady(connA, hello("Galaxy"), authenticated = true, peerFingerprint = "a".repeat(64))
        b.coordinator.onSessionReady(connB, hello("Pixel"), authenticated = true, peerFingerprint = "a".repeat(64))
        val routeB = route(connB, b.coordinator)
        val routeA = route(connA, a.coordinator)

        val transferId = a.coordinator.sendFiles(
            listOf(
                FileMetadata(
                    fileId = UUID.randomUUID().toString(), fileName = "photo.bin",
                    mimeType = "application/octet-stream", fileSize = data.size.toLong(),
                    sourceUri = "content://test/photo.bin",
                )
            )
        )
        assertNotNull(transferId)

        // Receiver sees the consent request; nothing received before accept.
        withTimeout(10_000) {
            while (b.coordinator.state.value.incomingOffer == null) delay(20)
        }
        assertTrue(!File(b.receiveRoot, "photo.bin").exists())
        b.coordinator.acceptIncoming()

        withTimeout(20_000) {
            while (true) {
                val aState = a.history.sessions[transferId]?.state
                val bState = b.history.sessions[transferId]?.state
                if (aState == TransferState.COMPLETED && bState == TransferState.COMPLETED) break
                delay(50)
            }
        }
        val received = File(b.receiveRoot, "photo.bin")
        assertTrue(received.isFile)
        assertEquals(Sha256.ofBytes(data), Sha256.ofStream(received.inputStream()))
        assertEquals(
            IntegrityStatus.VERIFIED,
            a.history.sessions[transferId]?.integrityStatus,
        )
        assertEquals(
            IntegrityStatus.VERIFIED,
            b.history.sessions[transferId]?.integrityStatus,
        )
        routeA.cancel(); routeB.cancel()
        connA.close(); connB.close()
        Unit
    }

    @Test
    fun `declined offer is recorded rejected on both sides`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val (connA, connB) = pipePair(sessionId)
        val sourceDir = Files.createTempDirectory("airmesh-coordinator-src2").toFile()
        val source = File(sourceDir, "doc.bin").apply { writeBytes(ByteArray(5_000) { 3 }) }
        val a = side(mapOf("doc.bin" to source))
        val b = side(emptyMap())
        a.coordinator.onSessionReady(connA, hello("Galaxy"), authenticated = true, peerFingerprint = "a".repeat(64))
        b.coordinator.onSessionReady(connB, hello("Pixel"), authenticated = true, peerFingerprint = "a".repeat(64))
        val routeB = route(connB, b.coordinator)
        val routeA = route(connA, a.coordinator)

        val transferId = a.coordinator.sendFiles(
            listOf(
                FileMetadata(
                    fileId = UUID.randomUUID().toString(), fileName = "doc.bin",
                    mimeType = "application/octet-stream", fileSize = 5_000,
                    sourceUri = "content://test/doc.bin",
                )
            )
        )
        assertNotNull(transferId)
        withTimeout(10_000) {
            while (b.coordinator.state.value.incomingOffer == null) delay(20)
        }
        b.coordinator.rejectIncoming()
        withTimeout(10_000) {
            while (true) {
                val aState = a.history.sessions[transferId]?.state
                val bState = b.history.sessions[transferId]?.state
                if (aState == TransferState.REJECTED && bState == TransferState.REJECTED) break
                delay(50)
            }
        }
        assertTrue(!File(b.receiveRoot, "doc.bin").exists())
        routeA.cancel(); routeB.cancel()
        connA.close(); connB.close()
        Unit
    }
}
