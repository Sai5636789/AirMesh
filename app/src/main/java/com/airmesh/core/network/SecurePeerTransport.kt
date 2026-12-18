package com.airmesh.core.network

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.security.DeviceIdentityProvider
import com.airmesh.core.security.PinnedTrustManager
import com.airmesh.core.security.TlsContextFactory
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Production transport: mutually-authenticated TLS over TCP.
 *
 * Both sides present their Keystore device certificate; the peer's public
 * key fingerprint is captured by [PinnedTrustManager] and exposed on the
 * connection. Encryption is unconditional — there is no plaintext mode and
 * no downgrade path. Whether the presented identity may exchange files is
 * decided one layer up (pinned trust or explicit pairing approval), and the
 * transfer coordinator refuses payload until that decision is positive.
 *
 * The plain [DirectTcpPeerTransport] remains only as an isolated test
 * transport; production dependency injection binds this class.
 */
@Singleton
class SecurePeerTransport @Inject constructor(
    private val identity: DeviceIdentityProvider,
    private val dispatchers: DispatcherProvider,
) : PeerTransport {

    /** Test/loopback configuration; production uses the defaults. */
    var config: TransportConfig = TransportConfig()

    override suspend fun connect(host: String, port: Int, sessionId: UUID): PeerConnection {
        require(host.isNotBlank()) { "Host must not be blank" }
        require(port in 1..65_535) { "Invalid port: $port" }
        val trustManager = PinnedTrustManager()
        val context = TlsContextFactory.create(identity, trustManager)
        val raw = Socket()
        val socket = try {
            ioCancellable(onCancel = { runCatching { raw.close() } }) {
                raw.tcpNoDelay = true
                raw.keepAlive = true
                raw.connect(InetSocketAddress(host, port), config.connectTimeoutMillis)
                val tls = context.socketFactory.createSocket(
                    raw, host, port, true,
                ) as SSLSocket
                tls.useClientMode = true
                tls.enabledProtocols = TlsContextFactory.ENABLED_PROTOCOLS
                tls.soTimeout = config.readTimeoutMillis
                tls.startHandshake()
                tls
            }
        } catch (e: CancellationException) {
            runCatching { raw.close() }
            throw e
        } catch (e: SocketTimeoutException) {
            runCatching { raw.close() }
            throw TransportException("Timed out connecting to $host:$port", e)
        } catch (e: SSLException) {
            runCatching { raw.close() }
            throw TransportException("Secure connection failed: ${e.message}", e)
        } catch (e: IOException) {
            runCatching { raw.close() }
            if (currentCoroutineContext()[kotlinx.coroutines.Job]?.isCancelled == true) {
                throw CancellationException("Connection attempt cancelled").initCause(e)
            }
            throw TransportException("Could not connect to $host:$port: ${e.message}", e)
        }
        return tlsConnection(socket, sessionId, trustManager)
    }

    override suspend fun listen(port: Int): PeerServer {
        require(port in 0..65_535) { "Invalid port: $port" }
        val serverSocket = withContext(dispatchers.io) {
            try {
                ServerSocket(port, 1).apply {
                    reuseAddress = true
                    soTimeout = config.acceptTimeoutMillis
                }
            } catch (e: IOException) {
                throw TransportException("Could not listen on port $port: ${e.message}", e)
            }
        }
        return SecurePeerServer(serverSocket)
    }

    private fun tlsConnection(
        socket: SSLSocket,
        sessionId: UUID,
        trustManager: PinnedTrustManager,
    ): PeerConnection {
        val fingerprint = trustManager.presentedFingerprint
            ?: throw TransportException("Peer presented no identity during the TLS handshake")
        return StreamPeerConnection(
            input = socket.inputStream,
            output = socket.outputStream,
            sessionId = sessionId,
            dispatchers = dispatchers,
            bufferSize = config.bufferSize,
            remoteAddress = (socket.remoteSocketAddress as? InetSocketAddress)
                ?.address?.hostAddress ?: socket.inetAddress?.hostAddress,
            peerFingerprint = fingerprint,
            peerPublicKeyEncoded = trustManager.presentedPublicKeyEncoded,
            onClose = { runCatching { socket.close() } },
        )
    }

    private inner class SecurePeerServer(
        private val serverSocket: ServerSocket,
    ) : PeerServer {
        private val closed = AtomicBoolean(false)
        override val port: Int get() = serverSocket.localPort

        override suspend fun accept(sessionId: UUID): PeerConnection {
            check(!closed.get()) { "Server is closed" }
            val trustManager = PinnedTrustManager()
            val context = TlsContextFactory.create(identity, trustManager)
            val socket = try {
                ioCancellable(onCancel = { close() }) {
                    val raw = serverSocket.accept().apply {
                        tcpNoDelay = true
                        keepAlive = true
                    }
                    try {
                        val tls = context.socketFactory.createSocket(
                            raw,
                            raw.inetAddress?.hostAddress,
                            raw.port,
                            true,
                        ) as SSLSocket
                        tls.useClientMode = false
                        // Mutual authentication: the connecting peer must
                        // present its device certificate too.
                        tls.needClientAuth = true
                        tls.enabledProtocols = TlsContextFactory.ENABLED_PROTOCOLS
                        tls.soTimeout = config.readTimeoutMillis
                        tls.startHandshake()
                        tls
                    } catch (e: IOException) {
                        runCatching { raw.close() }
                        throw e
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw TransportException("Timed out waiting for the peer to connect", e)
            } catch (e: SSLException) {
                throw TransportException("Secure connection failed: ${e.message}", e)
            } catch (e: IOException) {
                if (closed.get() ||
                    currentCoroutineContext()[kotlinx.coroutines.Job]?.isCancelled == true
                ) {
                    throw CancellationException("Accept cancelled").initCause(e)
                }
                throw TransportException("Accept failed: ${e.message}", e)
            }
            return tlsConnection(socket, sessionId, trustManager)
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { serverSocket.close() }
            }
        }
    }

    private suspend fun <T> ioCancellable(
        onCancel: () -> Unit,
        block: () -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { onCancel() }
        CoroutineScope(dispatchers.io).launch {
            try {
                val result = block()
                if (continuation.isActive) continuation.resume(result)
            } catch (e: Throwable) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
        }
    }
}
