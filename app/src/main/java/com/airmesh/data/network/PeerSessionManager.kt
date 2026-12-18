package com.airmesh.data.network

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.TrustedDevice
import com.airmesh.core.security.DeviceIdentityProvider
import com.airmesh.core.security.PairingCode
import com.airmesh.core.security.TrustEvaluation
import com.airmesh.core.security.TrustEvaluator
import com.airmesh.domain.repositories.PairingRequest
import com.airmesh.domain.repositories.TrustedDeviceRepository
import com.airmesh.core.network.PeerConnection
import com.airmesh.core.network.PeerHandshake
import com.airmesh.core.network.PeerHelloInfo
import com.airmesh.core.network.PeerServer
import com.airmesh.core.network.PeerTransport
import com.airmesh.core.network.ProtocolException
import com.airmesh.core.network.ProtocolMessage
import com.airmesh.core.network.TransportConfig
import com.airmesh.core.network.TransportException
import com.airmesh.core.network.newSessionId
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Owns one peer protocol session: socket establishment (group owner listens,
 * the other side connects), handshake, keepalive and the incoming-message
 * loop. All state changes are reported through [Listener] with the session
 * generation so stale sessions cannot update newer UI state.
 *
 * Transfer-scoped messages are delegated to [transferHandler] (the transfer
 * coordinator), which enforces receiver consent and the authenticated-
 * session gate. The transport is mutually-authenticated TLS; after the
 * protocol handshake the presented fingerprint is evaluated against pinned
 * trust. Trusted peers are authenticated immediately. Unknown or changed
 * identities surface a [PairingRequest] and payload stays refused until the
 * user verifies the pairing code and approves, which pins the fingerprint.
 */
@Singleton
class PeerSessionManager @Inject constructor(
    private val transport: PeerTransport,
    private val trustedDevices: TrustedDeviceRepository,
    private val identity: DeviceIdentityProvider,
    private val dispatchers: DispatcherProvider,
) {
    interface Listener {
        fun onState(generation: Long, state: ConnectionState, detail: String? = null)
        fun onConnected(
            generation: Long,
            sessionId: UUID,
            peer: PeerHelloInfo,
            authenticated: Boolean,
            pairingRequest: PairingRequest?,
        )
        fun onAuthenticated(generation: Long)
        fun onDisconnected(generation: Long, reason: String?)
        fun onFailed(generation: Long, message: String)
    }

    /** Receives the live connection and every transfer-scoped frame. */
    interface TransferHandler {
        fun onSessionReady(
            connection: PeerConnection,
            peer: PeerHelloInfo,
            authenticated: Boolean,
            peerFingerprint: String?,
        )
        fun onAuthenticationChanged(authenticated: Boolean)
        fun onSessionEnded()
        /** Returns true when the message was consumed by the transfer layer. */
        suspend fun onTransferMessage(message: ProtocolMessage): Boolean
    }

    @Volatile var transferHandler: TransferHandler? = null

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val nonce = AtomicLong(0)

    @Volatile private var job: Job? = null
    @Volatile private var connection: PeerConnection? = null
    @Volatile private var server: PeerServer? = null
    @Volatile private var activeGeneration: Long = -1L
    @Volatile private var pendingPairing: PendingPairing? = null

    private data class PendingPairing(
        val generation: Long,
        val fingerprint: String,
        val displayName: String,
        val replacedFingerprint: String?,
        val listener: Listener,
    )

    val isActive: Boolean get() = job?.isActive == true || connection?.isClosed == false

    fun startAsGroupOwner(generation: Long, localDisplayName: String, listener: Listener) {
        start(generation, listener) {
            listener.onState(generation, ConnectionState.SOCKET_CONNECTING)
            val listening = transport.listen(TransportConfig.DEFAULT_PORT)
            server = listening
            try {
                val sessionId = newSessionId()
                val accepted = listening.accept(sessionId)
                connection = accepted
                handshakeAndRun(generation, accepted, localDisplayName, listener, asServer = true)
            } finally {
                listening.close()
                if (server === listening) server = null
            }
        }
    }

    fun startAsClient(
        generation: Long,
        groupOwnerAddress: String,
        localDisplayName: String,
        listener: Listener,
    ) {
        start(generation, listener) {
            listener.onState(generation, ConnectionState.SOCKET_CONNECTING)
            val sessionId = newSessionId()
            val connected = connectWithRetry(groupOwnerAddress, sessionId)
            connection = connected
            handshakeAndRun(generation, connected, localDisplayName, listener, asServer = false)
        }
    }

    /**
     * Pins the pending peer identity after the user verified the pairing
     * code on both devices. A changed identity replaces the old trust
     * record for that device name.
     */
    fun approvePairing() {
        val pending = pendingPairing ?: return
        pendingPairing = null
        scope.launch {
            val now = System.currentTimeMillis()
            pending.replacedFingerprint?.let { trustedDevices.removeTrust(it) }
            trustedDevices.trust(
                TrustedDevice(
                    fingerprint = pending.fingerprint,
                    displayName = pending.displayName,
                    pairedAtEpochMillis = now,
                    lastConnectedAtEpochMillis = now,
                )
            )
            if (activeGeneration == pending.generation) {
                transferHandler?.onAuthenticationChanged(true)
                pending.listener.onAuthenticated(pending.generation)
            }
        }
    }

    /** Refuses the pending identity; the session ends without trust. */
    fun rejectPairing() {
        val pending = pendingPairing ?: return
        pendingPairing = null
        if (activeGeneration == pending.generation) {
            pending.listener.onDisconnected(
                pending.generation,
                "Pairing was declined; the device was not trusted.",
            )
        }
        stop()
    }

    fun stop() {
        pendingPairing = null
        activeGeneration = -1L
        job?.cancel()
        job = null
        connection?.close()
        connection = null
        server?.close()
        server = null
        transferHandler?.onSessionEnded()
    }

    private fun start(generation: Long, listener: Listener, block: suspend () -> Unit) {
        stop()
        activeGeneration = generation
        job = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                // Deliberate stop/disconnect; the repository owns the UI state.
            } catch (e: ProtocolException) {
                if (activeGeneration == generation) {
                    listener.onFailed(generation, "Protocol error: ${e.message}")
                }
            } catch (e: TransportException) {
                if (activeGeneration == generation) {
                    listener.onFailed(generation, e.message ?: "Connection failed.")
                }
            } catch (e: IOException) {
                if (activeGeneration == generation) {
                    listener.onFailed(generation, "Connection failed: ${e.message}")
                }
            } catch (e: Exception) {
                if (activeGeneration == generation) {
                    listener.onFailed(generation, "Connection failed: ${e.message}")
                }
            } finally {
                connection?.close()
                connection = null
                server?.close()
                server = null
            }
        }
    }

    /**
     * The group can form before the owner's listening socket exists, so the
     * client retries briefly instead of failing on the first refusal.
     */
    private suspend fun connectWithRetry(host: String, sessionId: UUID): PeerConnection {
        var lastFailure: Exception? = null
        val deadlineAttempts = 8
        for (attempt in 1..deadlineAttempts) {
            try {
                return transport.connect(host, TransportConfig.DEFAULT_PORT, sessionId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailure = e
                if (attempt < deadlineAttempts) delay(1_000L * attempt.coerceAtMost(3))
            }
        }
        throw TransportException(
            "Could not reach the group owner at $host:${TransportConfig.DEFAULT_PORT}. " +
                (lastFailure?.message ?: ""),
            lastFailure,
        )
    }

    private suspend fun handshakeAndRun(
        generation: Long,
        peerConnection: PeerConnection,
        localDisplayName: String,
        listener: Listener,
        asServer: Boolean,
    ) {
        listener.onState(generation, ConnectionState.AUTHENTICATING)
        val peer = if (asServer) {
            PeerHandshake.asServer(peerConnection, localDisplayName)
        } else {
            PeerHandshake.asClient(peerConnection, localDisplayName)
        }
        if (activeGeneration != generation) return
        val fingerprint = peerConnection.peerFingerprint
            ?: throw TransportException(
                "The peer session carries no authenticated identity; refusing it."
            )
        val trusted = trustedDevices.trustedDevices()
        var pairingRequest: PairingRequest? = null
        val authenticated = when (val evaluation =
            TrustEvaluator.evaluate(fingerprint, peer.displayName, trusted)) {
            is TrustEvaluation.Trusted -> {
                trustedDevices.trust(
                    evaluation.device.copy(
                        displayName = peer.displayName.ifBlank { evaluation.device.displayName },
                        lastConnectedAtEpochMillis = System.currentTimeMillis(),
                    )
                )
                true
            }
            TrustEvaluation.Unknown -> {
                pairingRequest = buildPairingRequest(peerConnection, peer, fingerprint, false)
                pendingPairing = PendingPairing(
                    generation, fingerprint, peer.displayName, null, listener,
                )
                false
            }
            is TrustEvaluation.IdentityChanged -> {
                pairingRequest = buildPairingRequest(peerConnection, peer, fingerprint, true)
                pendingPairing = PendingPairing(
                    generation, fingerprint, peer.displayName,
                    evaluation.existing.fingerprint, listener,
                )
                false
            }
        }
        if (activeGeneration != generation) return
        listener.onConnected(
            generation, peerConnection.sessionId, peer, authenticated, pairingRequest,
        )
        transferHandler?.onSessionReady(peerConnection, peer, authenticated, fingerprint)
        runMessageLoop(generation, peerConnection, listener)
    }

    private fun buildPairingRequest(
        peerConnection: PeerConnection,
        peer: PeerHelloInfo,
        fingerprint: String,
        identityChanged: Boolean,
    ): PairingRequest {
        val peerKey = peerConnection.peerPublicKeyEncoded
            ?: throw TransportException("Peer public key unavailable for pairing")
        return PairingRequest(
            peerName = peer.displayName,
            fingerprint = fingerprint,
            pairingCode = PairingCode.derive(identity.publicKeyEncoded(), peerKey),
            identityChanged = identityChanged,
        )
    }

    private suspend fun runMessageLoop(
        generation: Long,
        peerConnection: PeerConnection,
        listener: Listener,
    ) {
        val keepalive = scope.launch {
            while (isActive && activeGeneration == generation && !peerConnection.isClosed) {
                delay(KEEPALIVE_INTERVAL_MILLIS)
                runCatching {
                    withTimeout(SEND_TIMEOUT_MILLIS) {
                        peerConnection.send(
                            ProtocolMessage.Ping(peerConnection.sessionId, nonce.incrementAndGet())
                        )
                    }
                }.onFailure { return@launch }
            }
        }
        try {
            while (activeGeneration == generation) {
                val message = peerConnection.receive()
                if (message == null) {
                    if (activeGeneration == generation) {
                        listener.onDisconnected(generation, "The peer closed the connection.")
                    }
                    return
                }
                when (message) {
                    is ProtocolMessage.Ping -> peerConnection.send(
                        ProtocolMessage.Pong(peerConnection.sessionId, message.nonce)
                    )
                    is ProtocolMessage.Pong -> Unit // keepalive acknowledgement
                    is ProtocolMessage.PairingRequired -> Unit // already surfaced at handshake
                    is ProtocolMessage.TransferOffer,
                    is ProtocolMessage.TransferAccept,
                    is ProtocolMessage.TransferReject,
                    is ProtocolMessage.FileMetadataMessage,
                    is ProtocolMessage.FileChunk,
                    is ProtocolMessage.FileComplete,
                    is ProtocolMessage.TransferComplete,
                    is ProtocolMessage.TransferCancel,
                    is ProtocolMessage.TransferErrorMessage -> {
                        val handled = transferHandler?.onTransferMessage(message) ?: false
                        if (!handled) {
                            when (message) {
                                is ProtocolMessage.TransferOffer -> peerConnection.send(
                                    ProtocolMessage.TransferReject(
                                        sessionId = peerConnection.sessionId,
                                        transferId = message.transferId,
                                        reason = "Pairing approval is required " +
                                            "before files can transfer.",
                                    )
                                )
                                is ProtocolMessage.TransferCancel ->
                                    listener.onDisconnected(
                                        generation, message.reason.ifBlank { null })
                                is ProtocolMessage.TransferErrorMessage ->
                                    listener.onFailed(generation, message.message)
                                else -> peerConnection.send(
                                    ProtocolMessage.TransferErrorMessage(
                                        sessionId = peerConnection.sessionId,
                                        transferId = message.transferId,
                                        code = "unexpected_message",
                                        message = "${message.type.name} is not accepted " +
                                            "in this session state.",
                                    )
                                )
                            }
                        }
                    }
                    else -> peerConnection.send(
                        ProtocolMessage.TransferErrorMessage(
                            sessionId = peerConnection.sessionId,
                            transferId = message.transferId,
                            code = "unexpected_message",
                            message = "${message.type.name} is not accepted in this session state.",
                        )
                    )
                }
            }
        } finally {
            keepalive.cancel()
            transferHandler?.onSessionEnded()
        }
    }

    private companion object {
        const val KEEPALIVE_INTERVAL_MILLIS: Long = 15_000
        const val SEND_TIMEOUT_MILLIS: Long = 10_000
    }
}
