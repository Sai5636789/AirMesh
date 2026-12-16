package com.airmesh.core.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.TransferState
import com.airmesh.core.network.DirectTcpPeerTransport
import com.airmesh.core.network.ProtocolMessage
import com.airmesh.core.network.TransportConfig
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Full engine transfer over real loopback TCP sockets. Written for a normal
 * machine/CI: in the build VM, sandbox TCP interception breaks Java client
 * connections, so this is attempted there and reported honestly rather than
 * claimed.
 */
class LoopbackTransferTest {

    private val dispatchers = DispatcherProvider(
        io = Dispatchers.IO, default = Dispatchers.Default, main = Dispatchers.IO,
    )

    @Test
    fun `file transfers over real loopback sockets with verified integrity`() = runBlocking {
        val transport = DirectTcpPeerTransport(dispatchers).apply {
            config = TransportConfig(
                connectTimeoutMillis = 5_000,
                readTimeoutMillis = 30_000,
                acceptTimeoutMillis = 10_000,
            )
        }
        val engine = FileTransferEngine(dispatchers = dispatchers)
        val sessionId = UUID.randomUUID()
        val server = transport.listen(0)
        val accepted = async { server.accept(sessionId) }
        val client = transport.connect("127.0.0.1", server.port, sessionId)
        val serverConnection = withTimeout(10_000) { accepted.await() }

        fun pump(connection: com.airmesh.core.network.PeerConnection): Channel<ProtocolMessage> {
            val channel = Channel<ProtocolMessage>(16)
            launch {
                try {
                    while (true) {
                        val message = connection.receive() ?: break
                        channel.send(message)
                    }
                } catch (e: Exception) {
                    // Closed at test end.
                } finally {
                    channel.close()
                }
            }
            return channel
        }

        val inboxClient = pump(client)
        val inboxServer = pump(serverConnection)
        val root = Files.createTempDirectory("airmesh-loopback-test").toFile()
        val store = DirectoryIncomingFileStore(root)
        val data = Random(13).nextBytes(512 * 1024)
        val file = PreparedOutgoingFile(
            metadata = FileMetadata(
                fileId = UUID.randomUUID().toString(),
                fileName = "loopback.bin",
                mimeType = "application/octet-stream",
                fileSize = data.size.toLong(),
                sha256 = Sha256.ofBytes(data),
            ),
            openStream = { ByteArrayInputStream(data) },
        )
        val transferId = UUID.randomUUID()
        val sender = async { engine.send(client, inboxClient, transferId, listOf(file)) }
        val offer = withTimeout(10_000) { inboxServer.receive() } as ProtocolMessage.TransferOffer
        val receiver = async {
            engine.receive(serverConnection, inboxServer, offer, store)
        }
        assertEquals(TransferState.COMPLETED, withTimeout(30_000) { sender.await() }.state)
        assertEquals(TransferState.COMPLETED, withTimeout(30_000) { receiver.await() }.state)
        assertEquals(
            Sha256.ofBytes(data),
            Sha256.ofStream(File(root, "loopback.bin").inputStream()),
        )
        client.close()
        serverConnection.close()
        server.close()
        Unit
    }
}
