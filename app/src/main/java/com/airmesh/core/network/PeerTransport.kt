package com.airmesh.core.network

import com.airmesh.core.common.DispatcherProvider
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One established framed-protocol connection. [receive] is sequential: a
 * single consumer reads messages in order (handshake first, then the session
 * loop). [send] is safe to call concurrently; frames never interleave.
 */
interface PeerConnection : Closeable {
    val sessionId: UUID
    val remoteAddress: String?
    val isClosed: Boolean

    /**
     * Fingerprint of the peer identity authenticated by the transport
     * (TLS client/server certificate), or null when the transport carries
     * no identity (in-memory test pipes). Payload transfer requires a
     * non-null fingerprint that is trusted or pairing-approved.
     */
    val peerFingerprint: String? get() = null

    /** Encoded peer public key, when the transport authenticated one. */
    val peerPublicKeyEncoded: ByteArray? get() = null

    suspend fun send(message: ProtocolMessage)

    /** Next message, or null when the peer closed cleanly at a frame boundary. */
    suspend fun receive(): ProtocolMessage?

    override fun close()
}

/** Listening side of a [PeerTransport]; the Wi-Fi Direct group owner listens. */
interface PeerServer : Closeable {
    val port: Int
    suspend fun accept(sessionId: UUID): PeerConnection
    override fun close()
}

/**
 * Transport abstraction over the framed protocol. Wi-Fi Direct supplies the
 * addresses (group owner listens, the other device connects); the same
 * implementation serves loopback and same-LAN tests without simulating
 * discovery.
 */
interface PeerTransport {
    suspend fun connect(host: String, port: Int, sessionId: UUID): PeerConnection
    suspend fun listen(port: Int): PeerServer
}

data class TransportConfig(
    val connectTimeoutMillis: Int = 5_000,
    val readTimeoutMillis: Int = 45_000,
    val acceptTimeoutMillis: Int = 60_000,
    val bufferSize: Int = 64 * 1024,
) {
    init {
        require(connectTimeoutMillis > 0) { "Connect timeout must be positive" }
        require(readTimeoutMillis > 0) { "Read timeout must be positive" }
        require(acceptTimeoutMillis > 0) { "Accept timeout must be positive" }
        require(bufferSize >= 8 * 1024) { "Buffer is too small" }
    }

    companion object {
        /** Fixed port the group owner listens on inside the Wi-Fi Direct group. */
        const val DEFAULT_PORT: Int = 8_988
    }
}

class TransportException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * TCP implementation with bounded buffers, connect/read/accept timeouts and
 * cancellation that actually closes the blocking socket. All blocking I/O
 * runs on the IO dispatcher.
 */
@Singleton
class DirectTcpPeerTransport @Inject constructor(
    private val dispatchers: DispatcherProvider,
) : PeerTransport {

    /** Test/loopback configuration; production uses the defaults. */
    var config: TransportConfig = TransportConfig()

    override suspend fun connect(host: String, port: Int, sessionId: UUID): PeerConnection {
        require(host.isNotBlank()) { "Host must not be blank" }
        require(port in 1..65_535) { "Invalid port: $port" }
        val socket = Socket()
        try {
            ioCancellable(dispatchers, onCancel = { runCatching { socket.close() } }) {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.connect(InetSocketAddress(host, port), config.connectTimeoutMillis)
            }
        } catch (e: CancellationException) {
            runCatching { socket.close() }
            throw e
        } catch (e: SocketTimeoutException) {
            runCatching { socket.close() }
            throw TransportException("Timed out connecting to $host:$port", e)
        } catch (e: IOException) {
            runCatching { socket.close() }
            if (currentCoroutineContext()[kotlinx.coroutines.Job]?.isCancelled == true) {
                throw CancellationException("Connection attempt cancelled").initCause(e)
            }
            throw TransportException("Could not connect to $host:$port: ${e.message}", e)
        }
        return TcpPeerConnection(socket, sessionId, dispatchers, config)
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
        return TcpPeerServer(serverSocket, dispatchers, config)
    }

    private class TcpPeerServer(
        private val serverSocket: ServerSocket,
        private val dispatchers: DispatcherProvider,
        private val config: TransportConfig,
    ) : PeerServer {
        private val closed = AtomicBoolean(false)
        override val port: Int get() = serverSocket.localPort

        override suspend fun accept(sessionId: UUID): PeerConnection {
            check(!closed.get()) { "Server is closed" }
            val socket = try {
                ioCancellable(dispatchers, onCancel = { close() }) {
                    serverSocket.accept().apply {
                        tcpNoDelay = true
                        keepAlive = true
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                throw TransportException("Timed out waiting for the peer to connect", e)
            } catch (e: IOException) {
                if (closed.get() || currentCoroutineContext()[kotlinx.coroutines.Job]?.isCancelled == true) {
                    throw CancellationException("Accept cancelled").initCause(e)
                }
                throw TransportException("Accept failed: ${e.message}", e)
            }
            return TcpPeerConnection(socket, sessionId, dispatchers, config)
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { serverSocket.close() }
            }
        }
    }

    private class TcpPeerConnection(
        private val socket: Socket,
        override val sessionId: UUID,
        private val dispatchers: DispatcherProvider,
        config: TransportConfig,
    ) : PeerConnection {
        private val closed = AtomicBoolean(false)
        private val sendMutex = Mutex()
        private val input = BufferedInputStream(socket.getInputStream(), config.bufferSize)
        private val output = BufferedOutputStream(socket.getOutputStream(), config.bufferSize)

        override val remoteAddress: String?
            get() = (socket.remoteSocketAddress as? InetSocketAddress)?.address?.hostAddress
                ?: socket.inetAddress?.hostAddress

        override val isClosed: Boolean get() = closed.get() || socket.isClosed

        init {
            socket.soTimeout = config.readTimeoutMillis
        }

        override suspend fun send(message: ProtocolMessage) {
            require(message.sessionId == sessionId) { "Message session does not match connection session" }
            check(!isClosed) { "Connection is closed" }
            val frame = ProtocolCodec.encode(message)
            sendMutex.withLock {
                try {
                    ioCancellable(dispatchers, onCancel = { close() }) {
                        output.write(frame)
                        output.flush()
                    }
                } catch (e: IOException) {
                    close()
                    throw TransportException("Send failed: ${e.message}", e)
                }
            }
        }

        override suspend fun receive(): ProtocolMessage? {
            if (isClosed) return null
            val message = try {
                ioCancellable(dispatchers, onCancel = { close() }) {
                    ProtocolCodec.read(input)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SocketTimeoutException) {
                close()
                throw TransportException("Timed out waiting for peer data", e)
            } catch (e: ProtocolException) {
                close()
                throw e
            } catch (e: IOException) {
                close()
                if (currentCoroutineContext()[kotlinx.coroutines.Job]?.isCancelled == true) {
                    throw CancellationException("Receive cancelled").initCause(e)
                }
                throw TransportException("Receive failed: ${e.message}", e)
            }
            if (message == null) {
                close()
                return null
            }
            if (message.sessionId != sessionId) {
                close()
                throw ProtocolException("Frame session ID does not match the connection session")
            }
            return message
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { input.close() }
                runCatching { output.close() }
                runCatching { socket.close() }
            }
        }
    }
}

/**
 * Runs a blocking socket operation on the IO dispatcher such that cancelling
 * the calling coroutine runs [onCancel] immediately (closing the socket),
 * which is what actually unblocks connect/accept/read/write.
 */
private suspend fun <T> ioCancellable(
    dispatchers: DispatcherProvider,
    onCancel: () -> Unit,
    block: () -> T,
): T = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { onCancel() }
    CoroutineScope(dispatchers.io).launch {
        try {
            val result = block()
            if (continuation.isActive) {
                continuation.resume(result)
            } else if (result is Closeable) {
                runCatching { result.close() }
            }
        } catch (e: Throwable) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }
    }
}

/** True when [host] resolves to a loopback address; used by tests/docs only. */
fun isLoopbackHost(host: String): Boolean =
    runCatching { InetAddress.getByName(host).isLoopbackAddress }.getOrDefault(false)
