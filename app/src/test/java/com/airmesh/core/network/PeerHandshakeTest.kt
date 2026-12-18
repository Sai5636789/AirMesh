package com.airmesh.core.network

import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerHandshakeTest {

    private class FakeConnection(
        override val sessionId: UUID,
        private val incoming: Channel<ProtocolMessage>,
        private val outgoing: Channel<ProtocolMessage>,
    ) : PeerConnection {
        private val closed = AtomicBoolean(false)
        override val remoteAddress: String? = "fake"
        override val isClosed: Boolean get() = closed.get()

        override suspend fun send(message: ProtocolMessage) {
            check(!closed.get()) { "closed" }
            outgoing.send(message)
        }

        override suspend fun receive(): ProtocolMessage? =
            if (closed.get()) null else incoming.receive()

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                incoming.close()
                outgoing.close()
            }
        }
    }

    private fun pair(sessionId: UUID): Pair<FakeConnection, FakeConnection> {
        val aToB = Channel<ProtocolMessage>(Channel.UNLIMITED)
        val bToA = Channel<ProtocolMessage>(Channel.UNLIMITED)
        return FakeConnection(sessionId, bToA, aToB) to FakeConnection(sessionId, aToB, bToA)
    }

    @Test
    fun `handshake negotiates protocol inside the secure session`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val (client, server) = pair(sessionId)
        val serverResult = async { PeerHandshake.asServer(server, "Galaxy") }
        val clientResult = PeerHandshake.asClient(client, "Pixel")

        assertEquals("Galaxy", clientResult.displayName)
        assertEquals(false, clientResult.pairingRequired)
        val serverInfo = withTimeout(5_000) { serverResult.await() }
        assertEquals("Pixel", serverInfo.displayName)
        assertEquals(false, serverInfo.pairingRequired)
        client.close()
        server.close()
    }

    @Test
    fun `handshake rejects a non-hello first message`() = runBlocking {
        val sessionId = UUID.randomUUID()
        val (client, server) = pair(sessionId)
        client.send(ProtocolMessage.Ping(sessionId, 1L))
        assertThrows(ProtocolException::class.java) {
            runBlocking { PeerHandshake.asServer(server, "Galaxy") }
        }
        client.close()
        server.close()
    }
}
