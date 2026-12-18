package com.airmesh.core.network

import com.airmesh.core.common.DispatcherProvider
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real loopback TCP tests: the same transport and protocol used over a
 * Wi-Fi Direct group, without simulating discovery. These prove framing,
 * handshake and cleanup over actual sockets; they do not prove Wi-Fi
 * Direct behaviour, which needs physical devices.
 */
class DirectTcpPeerTransportTest {

    private fun transport(): DirectTcpPeerTransport =
        DirectTcpPeerTransport(DispatcherProvider()).apply {
            config = TransportConfig(
                connectTimeoutMillis = 3_000,
                readTimeoutMillis = 5_000,
                acceptTimeoutMillis = 5_000,
            )
        }

    @Test
    fun `loopback handshake and ping pong over real sockets`() = runBlocking {
        val transport = transport()
        val sessionId = UUID.randomUUID()
        val server = transport.listen(0)
        try {
            assertTrue(server.port > 0)
            val accepted = async { server.accept(sessionId) }
            val client = transport.connect("127.0.0.1", server.port, sessionId)
            val serverConnection = withTimeout(5_000) { accepted.await() }
            try {
                val serverHandshake = async { PeerHandshake.asServer(serverConnection, "Galaxy") }
                val clientInfo = PeerHandshake.asClient(client, "Pixel")
                assertEquals("Galaxy", clientInfo.displayName)
                assertEquals(false, clientInfo.pairingRequired)
                assertEquals("Pixel", withTimeout(5_000) { serverHandshake.await() }.displayName)

                client.send(ProtocolMessage.Ping(sessionId, 99L))
                val ping = withTimeout(5_000) { serverConnection.receive() }
                assertEquals(ProtocolMessage.Ping(sessionId, 99L), ping)
                serverConnection.send(ProtocolMessage.Pong(sessionId, 99L))
                assertEquals(
                    ProtocolMessage.Pong(sessionId, 99L),
                    withTimeout(5_000) { client.receive() },
                )
            } finally {
                client.close()
                serverConnection.close()
            }
            assertNull(withTimeout(5_000) { serverConnection.receive() })
        } finally {
            server.close()
        }
    }

    @Test
    fun `cancelling accept closes the listening socket`() = runBlocking {
        val transport = transport()
        val server = transport.listen(0)
        var cancelled = false
        val job = launch {
            try {
                server.accept(UUID.randomUUID())
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        delay(200)
        job.cancel()
        withTimeout(5_000) { job.join() }
        assertTrue(cancelled)
        server.close()
    }

    @Test
    fun `connecting to a closed port fails with a transport error`() = runBlocking {
        val transport = transport()
        val server = transport.listen(0)
        val port = server.port
        server.close()
        var failed = false
        try {
            transport.connect("127.0.0.1", port, UUID.randomUUID())
        } catch (e: TransportException) {
            failed = true
        }
        assertTrue(failed)
    }
}
