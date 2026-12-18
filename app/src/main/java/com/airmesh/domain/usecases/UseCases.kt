package com.airmesh.domain.usecases

import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.core.model.Device
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.core.model.TrustedDevice
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.SettingsRepository
import com.airmesh.domain.repositories.TransferController
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.repositories.TransferUiState
import com.airmesh.domain.repositories.TrustedDeviceRepository
import com.airmesh.domain.repositories.UserSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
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
    private val controller: TransferController,
) {
    /**
     * Cancels the live engine transfer when [transferId] is the active one
     * (the peer is notified and partial data cleaned up); otherwise marks a
     * stale non-terminal history record cancelled.
     */
    suspend operator fun invoke(transferId: String) {
        if (controller.state.value.activeTransferId == transferId &&
            controller.state.value.isTransferActive
        ) {
            controller.cancelActive()
        } else {
            repository.updateState(transferId, TransferState.CANCELLED)
        }
    }
}

class ObserveTransferStateUseCase @Inject constructor(
    private val controller: TransferController,
) {
    operator fun invoke(): StateFlow<TransferUiState> = controller.state
}

class SendFilesUseCase @Inject constructor(
    private val controller: TransferController,
) {
    /** Returns the transfer ID, or null when the send could not start. */
    operator fun invoke(files: List<FileMetadata>): String? = controller.sendFiles(files)
}

class AcceptIncomingTransferUseCase @Inject constructor(
    private val controller: TransferController,
) {
    operator fun invoke() = controller.acceptIncoming()
}

class RejectIncomingTransferUseCase @Inject constructor(
    private val controller: TransferController,
) {
    operator fun invoke() = controller.rejectIncoming()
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

class ApprovePairingUseCase @Inject constructor(
    private val repository: DiscoveryRepository,
) {
    operator fun invoke() = repository.approvePairing()
}

class RejectPairingUseCase @Inject constructor(
    private val repository: DiscoveryRepository,
) {
    operator fun invoke() = repository.rejectPairing()
}

class ObserveDiscoveryStateUseCase @Inject constructor(
    private val repository: DiscoveryRepository,
) {
    operator fun invoke(): StateFlow<com.airmesh.domain.repositories.DiscoveryUiState> =
        repository.state
}
