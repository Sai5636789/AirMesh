package com.airmesh.data.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferProgress
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.network.PeerConnection
import com.airmesh.core.network.PeerHelloInfo
import com.airmesh.core.network.ProtocolMessage
import com.airmesh.core.transfer.FileTransferEngine
import com.airmesh.core.transfer.IncomingFileStore
import com.airmesh.core.transfer.OutgoingPreparer
import com.airmesh.core.transfer.ProgressThrottler
import com.airmesh.core.transfer.TransferPreparationException
import com.airmesh.data.network.PeerSessionManager
import com.airmesh.domain.repositories.IncomingOffer
import com.airmesh.domain.repositories.TransferController
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.TransferUiState
import com.airmesh.services.TransferServiceLauncher
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Drives [FileTransferEngine] over the live peer session and persists real
 * outcomes to history.
 *
 * Security gate: payload moves only over an authenticated session —
 * mutually-authenticated TLS whose presented fingerprint is pinned as
 * trusted or explicitly pairing-approved by the user. Until then
 * [TransferUiState.payloadAllowed] stays false, outgoing sends are refused
 * with a clear message, and incoming offers are rejected. There is no
 * plaintext or unauthenticated fallback.
 *
 * Receiver consent is explicit: an incoming offer is surfaced to the UI and
 * no payload is accepted until the user accepts; payload frames arriving
 * before acceptance are not routed to the engine at all.
 */
@Singleton
class TransferCoordinator @Inject constructor(
    sessions: PeerSessionManager,
    private val history: TransferHistoryRepository,
    private val preparer: OutgoingPreparer,
    private val store: IncomingFileStore,
    private val engine: FileTransferEngine,
    private val serviceLauncher: TransferServiceLauncher,
    private val dispatchers: DispatcherProvider,
) : TransferController, PeerSessionManager.TransferHandler {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val historyMutex = Mutex()
    private val progressWriteThrottler = ProgressThrottler(minIntervalMillis = 1_000)

    @Volatile private var connection: PeerConnection? = null
    @Volatile private var peerName: String? = null
    @Volatile private var inbox: Channel<ProtocolMessage>? = null
    @Volatile private var activeJob: Job? = null
    @Volatile private var activeTransferId: UUID? = null
    @Volatile private var pendingOffer: ProtocolMessage.TransferOffer? = null
    @Volatile private var peerFingerprint: String? = null

    /** Transfer IDs already seen this session; duplicates are rejected. */
    private val seenTransferIds = mutableSetOf<UUID>()

    private val _state = MutableStateFlow(TransferUiState())
    override val state: StateFlow<TransferUiState> = _state.asStateFlow()

    init {
        sessions.transferHandler = this
    }

    // PeerSessionManager.TransferHandler

    override fun onSessionReady(
        connection: PeerConnection,
        peer: PeerHelloInfo,
        authenticated: Boolean,
        peerFingerprint: String?,
    ) {
        this.connection = connection
        peerName = peer.displayName
        this.peerFingerprint = peerFingerprint
        synchronized(seenTransferIds) { seenTransferIds.clear() }
        inbox = Channel(INBOX_CAPACITY)
        _state.update {
            it.copy(
                payloadAllowed = authenticated,
                peerName = peer.displayName,
                errorMessage = null,
            )
        }
    }

    override fun onAuthenticationChanged(authenticated: Boolean) {
        _state.update { it.copy(payloadAllowed = authenticated) }
    }

    override fun onSessionEnded() {
        connection = null
        peerName = null
        peerFingerprint = null
        inbox?.close()
        inbox = null
        val pending = pendingOffer
        pendingOffer = null
        if (pending != null) {
            scope.launch {
                persist {
                    history.updateState(
                        pending.transferId.toString(),
                        TransferState.FAILED,
                        "The connection was lost before the request was answered.",
                    )
                }
            }
        }
        _state.update {
            it.copy(payloadAllowed = false, peerName = null, incomingOffer = null)
        }
    }

    override suspend fun onTransferMessage(message: ProtocolMessage): Boolean {
        return when (message) {
            is ProtocolMessage.TransferOffer -> {
                handleOffer(message)
                true
            }
            else -> {
                val active = activeTransferId
                val channel = inbox
                if (active != null && channel != null && message.transferId == active) {
                    // Bounded channel: a slow receiver applies backpressure
                    // all the way to the socket instead of buffering unbounded.
                    // The send is time-bounded so a wedged engine can never
                    // block the session loop (and keepalive) forever; on
                    // timeout the frame is refused and the session layer
                    // error-replies, failing the transfer honestly.
                    kotlinx.coroutines.withTimeoutOrNull(INBOX_SEND_TIMEOUT_MILLIS) {
                        channel.send(message)
                        true
                    } ?: false
                } else {
                    false
                }
            }
        }
    }

    private suspend fun handleOffer(offer: ProtocolMessage.TransferOffer) {
        val conn = connection ?: return
        if (!_state.value.payloadAllowed) {
            runCatching {
                conn.send(
                    ProtocolMessage.TransferReject(
                        sessionId = conn.sessionId,
                        transferId = offer.transferId,
                        reason = "Pairing approval is required before files can transfer.",
                    )
                )
            }
            return
        }
        val duplicate = synchronized(seenTransferIds) {
            !seenTransferIds.add(offer.transferId)
        }
        if (duplicate) {
            runCatching {
                conn.send(
                    ProtocolMessage.TransferReject(
                        sessionId = conn.sessionId,
                        transferId = offer.transferId,
                        reason = "Duplicate transfer ID.",
                    )
                )
            }
            return
        }
        if (activeTransferId != null || pendingOffer != null) {
            runCatching {
                conn.send(
                    ProtocolMessage.TransferReject(
                        sessionId = conn.sessionId,
                        transferId = offer.transferId,
                        reason = "Another transfer is already in progress.",
                    )
                )
            }
            return
        }
        val files = offer.files.map { it.toDomain() }
        val rejection = engine.validateOffer(offer, store)
        recordSession(
            transferId = offer.transferId,
            direction = TransferDirection.RECEIVED,
            files = files,
            totalBytes = offer.totalBytes,
            state = if (rejection == null) {
                TransferState.WAITING_FOR_ACCEPTANCE
            } else {
                TransferState.REJECTED
            },
            errorMessage = rejection,
        )
        if (rejection != null) {
            runCatching {
                conn.send(
                    ProtocolMessage.TransferReject(conn.sessionId, offer.transferId, rejection)
                )
            }
            return
        }
        pendingOffer = offer
        _state.update {
            it.copy(
                incomingOffer = IncomingOffer(
                    transferId = offer.transferId.toString(),
                    peerName = peerName ?: "Nearby device",
                    files = files,
                    totalBytes = offer.totalBytes,
                ),
                errorMessage = null,
            )
        }
    }

    // TransferController

    override fun sendFiles(files: List<FileMetadata>): String? {
        val conn = connection
        if (conn == null) {
            _state.update { it.copy(errorMessage = "Connect to a nearby device first.") }
            return null
        }
        if (!_state.value.payloadAllowed) {
            _state.update {
                it.copy(
                    errorMessage = "Pairing approval is required before files can " +
                        "transfer. Verify the pairing code with the other device."
                )
            }
            return null
        }
        if (activeTransferId != null || pendingOffer != null) {
            _state.update { it.copy(errorMessage = "Another transfer is already in progress.") }
            return null
        }
        if (files.isEmpty()) {
            _state.update { it.copy(errorMessage = "Select at least one file.") }
            return null
        }
        val transferId = UUID.randomUUID()
        val channel = inbox ?: return null
        activeTransferId = transferId
        _state.update {
            it.copy(
                activeTransferId = transferId.toString(),
                activeState = TransferState.PREPARING,
                progress = null,
                currentFileName = null,
                errorMessage = null,
            )
        }
        serviceLauncher.onTransferActive()
        activeJob = scope.launch {
            val startedAt = System.currentTimeMillis()
            var prepared: List<com.airmesh.core.transfer.PreparedOutgoingFile> = emptyList()
            try {
                prepared = preparer.prepare(files)
                recordSession(
                    transferId = transferId,
                    direction = TransferDirection.SENT,
                    files = prepared.map { it.metadata },
                    totalBytes = prepared.sumOf { it.metadata.fileSize },
                    state = TransferState.CREATED,
                    errorMessage = null,
                )
                val result = engine.send(conn, channel, transferId, prepared, engineListener())
                finishTransfer(transferId, startedAt, result.state, result.integrityStatus,
                    result.error?.message)
            } catch (e: TransferPreparationException) {
                recordSession(
                    transferId = transferId,
                    direction = TransferDirection.SENT,
                    files = files,
                    totalBytes = files.sumOf { it.fileSize.coerceAtLeast(0) },
                    state = TransferState.FAILED,
                    errorMessage = e.message,
                )
                finishTransfer(transferId, startedAt, TransferState.FAILED,
                    IntegrityStatus.NOT_VERIFIED, e.message)
            } catch (e: CancellationException) {
                finishTransfer(transferId, startedAt, TransferState.CANCELLED,
                    IntegrityStatus.NOT_VERIFIED, "Cancelled by the user.")
            } finally {
                preparer.cleanup(prepared)
                clearActive(transferId)
            }
        }
        return transferId.toString()
    }

    override fun acceptIncoming() {
        val offer = pendingOffer ?: return
        val conn = connection ?: return
        val channel = inbox ?: return
        pendingOffer = null
        activeTransferId = offer.transferId
        _state.update {
            it.copy(
                incomingOffer = null,
                activeTransferId = offer.transferId.toString(),
                activeState = TransferState.ACCEPTED,
                progress = TransferProgress(0, offer.totalBytes),
                currentFileName = null,
                errorMessage = null,
            )
        }
        serviceLauncher.onTransferActive()
        activeJob = scope.launch {
            val startedAt = System.currentTimeMillis()
            try {
                val result = engine.receive(conn, channel, offer, store, engineListener())
                finishTransfer(offer.transferId, startedAt, result.state,
                    result.integrityStatus, result.error?.message)
            } catch (e: CancellationException) {
                finishTransfer(offer.transferId, startedAt, TransferState.CANCELLED,
                    IntegrityStatus.NOT_VERIFIED, "Cancelled by the user.")
            } finally {
                clearActive(offer.transferId)
            }
        }
    }

    override fun rejectIncoming() {
        val offer = pendingOffer ?: return
        pendingOffer = null
        _state.update { it.copy(incomingOffer = null) }
        scope.launch {
            connection?.let { conn ->
                runCatching {
                    conn.send(
                        ProtocolMessage.TransferReject(
                            sessionId = conn.sessionId,
                            transferId = offer.transferId,
                            reason = "Declined by the receiver.",
                        )
                    )
                }
            }
            persist {
                history.updateState(
                    offer.transferId.toString(),
                    TransferState.REJECTED,
                    "Declined by the receiver.",
                )
            }
        }
    }

    override fun cancelActive() {
        activeJob?.cancel()
    }

    private fun engineListener(): FileTransferEngine.Listener =
        object : FileTransferEngine.Listener {
            override fun onState(transferId: UUID, state: TransferState) {
                _state.update { current ->
                    if (current.activeTransferId == transferId.toString()) {
                        current.copy(activeState = state)
                    } else {
                        current
                    }
                }
                scope.launch {
                    persist { history.updateState(transferId.toString(), state, null) }
                }
            }

            override fun onProgress(
                transferId: UUID,
                progress: TransferProgress,
                currentFile: FileMetadata?,
            ) {
                _state.update { current ->
                    if (current.activeTransferId == transferId.toString()) {
                        current.copy(
                            progress = progress,
                            currentFileName = currentFile?.fileName ?: current.currentFileName,
                        )
                    } else {
                        current
                    }
                }
                if (progressWriteThrottler.shouldEmit(progress.bytesTransferred)) {
                    scope.launch {
                        persist {
                            history.updateProgress(
                                transferId.toString(),
                                progress.bytesTransferred,
                                progress.totalBytes,
                            )
                        }
                    }
                }
            }

            override fun onAccepted(transferId: UUID, acceptedFiles: List<FileMetadata>) {
                val total = acceptedFiles.sumOf { it.fileSize }
                scope.launch {
                    persist { history.updateProgress(transferId.toString(), 0, total) }
                }
            }

            override fun onFileCompleted(
                transferId: UUID,
                file: FileMetadata,
                savedUri: String?,
                integrity: IntegrityStatus,
            ) {
                scope.launch {
                    persist {
                        history.updateFileResult(
                            transferId.toString(),
                            file.fileId,
                            file.fileSize,
                            integrity,
                            savedUri,
                        )
                    }
                }
            }
        }

    private suspend fun recordSession(
        transferId: UUID,
        direction: TransferDirection,
        files: List<FileMetadata>,
        totalBytes: Long,
        state: TransferState,
        errorMessage: String?,
    ) {
        persist {
            history.recordSession(
                TransferSession(
                    transferId = transferId.toString(),
                    direction = direction,
                    peerName = peerName ?: "Nearby device",
                    peerFingerprint = peerFingerprint,
                    state = state,
                    files = files,
                    bytesTransferred = 0,
                    totalBytes = totalBytes,
                    startedAtEpochMillis = System.currentTimeMillis(),
                    completedAtEpochMillis = if (state.isTerminal) {
                        System.currentTimeMillis()
                    } else {
                        null
                    },
                    errorMessage = errorMessage,
                )
            )
        }
    }

    private suspend fun finishTransfer(
        transferId: UUID,
        startedAt: Long,
        state: TransferState,
        integrity: IntegrityStatus,
        errorMessage: String?,
    ) {
        persist {
            history.updateState(transferId.toString(), state, errorMessage)
            history.updateIntegrity(transferId.toString(), integrity)
            history.recordAttempt(
                transferId.toString(),
                startedAt,
                System.currentTimeMillis(),
                state,
                errorMessage,
            )
        }
        _state.update { current ->
            if (current.activeTransferId == transferId.toString()) {
                current.copy(
                    activeState = state,
                    errorMessage = if (state == TransferState.FAILED) {
                        errorMessage
                    } else {
                        current.errorMessage
                    },
                )
            } else {
                current
            }
        }
    }

    private fun clearActive(transferId: UUID) {
        if (activeTransferId == transferId) {
            activeTransferId = null
            activeJob = null
            // The foreground service observes the terminal state, posts the
            // outcome notification and stops itself.
        }
    }

    private suspend fun persist(block: suspend () -> Unit) {
        historyMutex.withLock { runCatching { block() } }
    }

    private companion object {
        const val INBOX_CAPACITY = 16
        const val INBOX_SEND_TIMEOUT_MILLIS = 30_000L
    }
}
