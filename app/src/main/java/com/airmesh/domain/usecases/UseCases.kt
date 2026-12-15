package com.airmesh.domain.usecases

import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.core.model.Device
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.model.TrustedDevice
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.SettingsRepository
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.TrustedDeviceRepository
import com.airmesh.domain.repositories.UserSettings
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ObserveRecentTransfersUseCase @Inject constructor(
    private val repository: TransferHistoryRepository,
) {
    operator fun invoke(limit: Int = 5): Flow<List<TransferSession>> = repository.observeRecent(limit)
}

class ObserveActiveTransfersUseCase @Inject constructor(
    private val repository: TransferHistoryRepository,
) {
    operator fun invoke(): Flow<List<TransferSession>> = repository.observeActive()
}

class ObserveHistoryUseCase @Inject constructor(
    private val repository: TransferHistoryRepository,
) {
    operator fun invoke(): Flow<List<TransferSession>> = repository.observeHistory()
}

class ClearHistoryUseCase @Inject constructor(
    private val repository: TransferHistoryRepository,
) {
    suspend operator fun invoke() = repository.clearHistory()
}

class CancelTransferUseCase @Inject constructor(
    private val repository: TransferHistoryRepository,
) {
    /** Marks a non-terminal session cancelled. The live engine hooks into
     * this state change once the transfer pipeline lands. */
    suspend operator fun invoke(transferId: String) =
        repository.updateState(transferId, TransferState.CANCELLED)
}

class ConnectToPeerUseCase @Inject constructor(
    private val repository: DiscoveryRepository,
) {
    operator fun invoke(device: Device) = repository.connect(device)
}

class DisconnectPeerUseCase @Inject constructor(
    private val repository: DiscoveryRepository,
) {
    operator fun invoke() = repository.disconnect()
}

class ObserveTrustedDevicesUseCase @Inject constructor(
    private val repository: TrustedDeviceRepository,
) {
    operator fun invoke(): Flow<List<TrustedDevice>> = repository.observeTrustedDevices()
}

class RemoveTrustedDeviceUseCase @Inject constructor(
    private val repository: TrustedDeviceRepository,
) {
    suspend operator fun invoke(fingerprint: String) = repository.removeTrust(fingerprint)
}

class ObserveSettingsUseCase @Inject constructor(
    private val repository: SettingsRepository,
) {
    operator fun invoke(): Flow<UserSettings> = repository.settings
}

class UpdateSettingsUseCase @Inject constructor(
    private val repository: SettingsRepository,
) {
    suspend fun displayName(name: String) = repository.setDisplayName(name.trim())
    suspend fun theme(theme: ThemePreference) = repository.setTheme(theme)
    suspend fun notifications(enabled: Boolean) = repository.setNotificationsEnabled(enabled)
    suspend fun discovery(enabled: Boolean) = repository.setDiscoveryEnabled(enabled)
    suspend fun saveToDownloads(enabled: Boolean) = repository.setSaveToDownloads(enabled)
}
