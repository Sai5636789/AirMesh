package com.airmesh.domain.repositories

import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.Device
import com.airmesh.core.model.FileMetadata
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
    suspend fun clearHistory()
}

interface TrustedDeviceRepository {
    fun observeTrustedDevices(): Flow<List<TrustedDevice>>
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
    val pairingRequired: Boolean = false,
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
interface DiscoveryRepository {
    val state: StateFlow<DiscoveryUiState>
    fun startDiscovery()
    fun stopDiscovery()
    fun connect(device: Device)
    fun disconnect()
}

/** Metadata for files the user picked through the Storage Access Framework. */
interface SelectedFilesRepository {
    suspend fun describe(uris: List<String>): List<FileMetadata>
}
