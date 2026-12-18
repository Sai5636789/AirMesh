package com.airmesh.core.network

import com.airmesh.core.common.DispatcherProvider
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Framed-protocol connection over any byte streams. The plain TCP transport
 * has its own socket implementation for isolated tests; production wraps
 * mutually-authenticated TLS streams (see SecurePeerTransport). Cancellation
 * closes the streams, which is what unblocks a pending read or write.
 */
class StreamPeerConnection(
    input: InputStream,
    output: OutputStream,
    override val sessionId: UUID,
    private val dispatchers: DispatcherProvider = DispatcherProvider(),
    bufferSize: Int = 64 * 1024,
    override val remoteAddress: String? = null,
    override val peerFingerprint: String? = null,
    override val peerPublicKeyEncoded: ByteArray? = null,
    private val onClose: () -> Unit = {},
) : PeerConnection {

    private val closed = AtomicBoolean(false)
    private val sendMutex = Mutex()
    private val input = BufferedInputStream(input, bufferSize)
    private val output = BufferedOutputStream(output, bufferSize)

    override val isClosed: Boolean get() = closed.get()

    override suspend fun send(message: ProtocolMessage) {
        require(message.sessionId == sessionId) { "Message session does not match connection session" }
        check(!isClosed) { "Connection is closed" }
        val frame = ProtocolCodec.encode(message)
        sendMutex.withLock {
            try {
                ioCancellable { output.write(frame); output.flush() }
            } catch (e: IOException) {
                close()
                throw TransportException("Send failed: ${e.message}", e)
            }
        }
    }

    override suspend fun receive(): ProtocolMessage? {
        if (isClosed) return null
        val message = try {
            ioCancellable { ProtocolCodec.read(input) }
        } catch (e: CancellationException) {
            throw e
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
            runCatching { onClose() }
        }
    }

    private suspend fun <T> ioCancellable(block: () -> T): T =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { close() }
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
