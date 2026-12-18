package com.airmesh.domain.repositories

import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.Device
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferProgress
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.model.TrustedDevice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface TransferHistoryRepository {
    fun observeHistory(): Flow<List<TransferSession>>
    fun observeRecent(limit: Int): Flow<List<TransferSession>>
    fun observeActive(): Flow<List<TransferSession>>
    fun observeSession(transferId: String): Flow<TransferSession?>
    suspend fun recordSession(session: TransferSession)
    suspend fun updateState(transferId: String, state: TransferState, errorMessage: String? = null)
    /** Throttled progress checkpoint; callers must not write per chunk. */
    suspend fun updateProgress(transferId: String, bytesTransferred: Long, totalBytes: Long)
    suspend fun updateIntegrity(transferId: String, integrity: IntegrityStatus)
    suspend fun updateFileResult(
        transferId: String,
        fileId: String,
        bytesTransferred: Long,
        integrity: IntegrityStatus,
        savedUri: String?,
    )
    suspend fun recordAttempt(
        transferId: String,
        startedAtEpochMillis: Long,
        endedAtEpochMillis: Long?,
        resultState: TransferState?,
        errorMessage: String?,
    )
    suspend fun clearHistory()

    /**
     * Marks sessions left non-terminal by process death as failed.
     * Resumption is not supported: interrupted transfers restart from the
     * beginning, and history must not claim they are still running.
     */
    suspend fun failStaleActiveSessions()
}

interface TrustedDeviceRepository {
    fun observeTrustedDevices(): Flow<List<TrustedDevice>>
    suspend fun trustedDevices(): List<TrustedDevice>
    suspend fun findByFingerprint(fingerprint: String): TrustedDevice?
    suspend fun trust(device: TrustedDevice)
    suspend fun removeTrust(fingerprint: String)
}

data class UserSettings(
    val displayName: String = "",
    val theme: ThemePreference = ThemePreference.DARK,
    val notificationsEnabled: Boolean = true,
    val discoveryEnabled: Boolean = true,
    val saveToDownloads: Boolean = true,
)

interface SettingsRepository {
    val settings: Flow<UserSettings>
    suspend fun setDisplayName(name: String)
    suspend fun setTheme(theme: ThemePreference)
    suspend fun setNotificationsEnabled(enabled: Boolean)
    suspend fun setDiscoveryEnabled(enabled: Boolean)
    suspend fun setSaveToDownloads(enabled: Boolean)
}

data class DiscoveryUiState(
    val connectionState: ConnectionState = ConnectionState.IDLE,
    val peers: List<Device> = emptyList(),
    val errorMessage: String? = null,
    val wifiDirectSupported: Boolean = true,
    val wifiEnabled: Boolean = true,
    val localDeviceName: String? = null,
    val selectedPeer: Device? = null,
    val peerDisplayName: String? = null,
    val sessionId: String? = null,
    val isGroupOwner: Boolean = false,
    val groupOwnerAddress: String? = null,
    /** True while connected over TLS but not yet pairing-approved. */
    val pairingRequired: Boolean = false,
    /** True only when the peer identity is pinned or pairing-approved. */
    val authenticated: Boolean = false,
    val pairingRequest: PairingRequest? = null,
) {
    val isBusyConnecting: Boolean
        get() = connectionState in setOf(
            ConnectionState.CONNECTING,
            ConnectionState.GROUP_FORMED,
            ConnectionState.SOCKET_CONNECTING,
            ConnectionState.AUTHENTICATING,
            ConnectionState.DISCONNECTING,
        )
    val isConnected: Boolean get() = connectionState == ConnectionState.CONNECTED
}

/** Nearby-device discovery and connection. Implementations must report only
 * devices and connection states the platform/transport actually produced —
 * never fabricated peers or progress. */
/**
 * A peer identity awaiting explicit user verification. [pairingCode] is
 * derived from both devices' public keys and must match the code shown on
 * the other device before approval. [identityChanged] means the peer claims
 * a trusted device's name with a different key; approving re-pairs and
 * replaces the old trust record.
 */
data class PairingRequest(
    val peerName: String,
    val fingerprint: String,
    val pairingCode: String,
    val identityChanged: Boolean = false,
)

interface DiscoveryRepository {
    val state: StateFlow<DiscoveryUiState>
    fun startDiscovery()
    fun stopDiscovery()
    fun connect(device: Device)
    fun disconnect()

    /** Trust the pending peer identity after the user verified the code. */
    fun approvePairing()

    /** Refuse the pending peer identity and end the session. */
    fun rejectPairing()
}

/** Metadata for files the user picked through the Storage Access Framework. */
interface SelectedFilesRepository {
    suspend fun describe(uris: List<String>): List<FileMetadata>
}

/** An incoming transfer request awaiting the user's explicit decision.
 * No payload moves until [TransferController.acceptIncoming] is called. */
data class IncomingOffer(
    val transferId: String,
    val peerName: String,
    val files: List<FileMetadata>,
    val totalBytes: Long,
)

/** Live engine state for the UI; persisted history remains the record. */
data class TransferUiState(
    val activeTransferId: String? = null,
    val activeState: TransferState? = null,
    val progress: TransferProgress? = null,
    val currentFileName: String? = null,
    val incomingOffer: IncomingOffer? = null,
    val errorMessage: String? = null,
    /** True only over an authenticated session: mutually-authenticated TLS
     * plus a pinned fingerprint or explicit pairing approval. */
    val payloadAllowed: Boolean = false,
    val peerName: String? = null,
) {
    val isTransferActive: Boolean
        get() = activeTransferId != null && activeState?.isTerminal == false
}

/**
 * Drives the transfer engine over the current peer session. Implementations
 * enforce receiver consent and refuse payload over unauthenticated sessions.
 */
interface TransferController {
    val state: StateFlow<TransferUiState>

    /** Prepares and offers [files] to the connected peer. Returns the
     * transfer ID, or null when the send could not start (see state error). */
    fun sendFiles(files: List<FileMetadata>): String?

    fun acceptIncoming()
    fun rejectIncoming()
    fun cancelActive()
}
