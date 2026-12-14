package com.airmesh.screenshots

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.domain.repositories.DiscoveryUiState
import com.airmesh.domain.repositories.UserSettings
import com.airmesh.presentation.devices.TrustedDevicesScreen
import com.airmesh.presentation.discovery.NearbyScreen
import com.airmesh.presentation.files.FileSelectionScreen
import com.airmesh.presentation.files.FileSelectionUiState
import com.airmesh.presentation.history.HistoryScreen
import com.airmesh.presentation.history.HistoryUiState
import com.airmesh.presentation.home.HomeScreen
import com.airmesh.presentation.home.HomeUiState
import com.airmesh.presentation.settings.SettingsScreen
import com.airmesh.presentation.transfer.TransferScreen
import org.junit.Rule
import org.junit.Test

/**
 * JVM screenshot tests (Paparazzi) — the build VM has no KVM/emulator, so
 * screens are rendered on the JVM in the signature dark theme. Sample data
 * here is test-only; production screens show real data or empty states.
 * Record with: ./gradlew recordPaparazziDebug
 */
class ScreenshotTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6)

    private fun snap(content: @Composable () -> Unit) {
        paparazzi.snapshot {
            AirMeshTheme {
                Box(
                    Modifier.fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                ) { content() }
            }
        }
    }

    private val sampleSession = TransferSession(
        transferId = "sample-1",
        direction = TransferDirection.RECEIVED,
        peerName = "Pixel 8",
        state = TransferState.COMPLETED,
        files = listOf(
            FileMetadata(
                fileId = "f1",
                fileName = "design-review.pdf",
                mimeType = "application/pdf",
                fileSize = 4_200_000,
            )
        ),
        bytesTransferred = 4_200_000,
        totalBytes = 4_200_000,
        startedAtEpochMillis = 1_700_000_000_000,
        completedAtEpochMillis = 1_700_000_012_000,
        integrityStatus = IntegrityStatus.VERIFIED,
    )

    @Test fun home() = snap {
        HomeScreen(
            HomeUiState(
                displayName = "Sai's Pixel",
                recentTransfers = listOf(sampleSession),
            )
        )
    }

    @Test fun nearbyScanning() = snap {
        NearbyScreen(
            state = DiscoveryUiState(connectionState = ConnectionState.DISCOVERING),
        )
    }

    @Test fun fileSelection() = snap {
        FileSelectionScreen(
            FileSelectionUiState(
                files = listOf(
                    FileMetadata("f1", "design-review.pdf", "application/pdf", 4_200_000),
                    FileMetadata("f2", "IMG_2041.jpg", "image/jpeg", 2_800_000),
                    FileMetadata("f3", "lecture.mp4", "video/mp4", 86_000_000),
                )
            )
        )
    }

    @Test fun transfer() = snap {
        TransferScreen(
            session = sampleSession.copy(
                state = TransferState.TRANSFERRING,
                direction = TransferDirection.SENT,
                bytesTransferred = 2_600_000,
                integrityStatus = IntegrityStatus.NOT_VERIFIED,
                completedAtEpochMillis = null,
            )
        )
    }

    @Test fun history() = snap {
        HistoryScreen(HistoryUiState(sessions = listOf(sampleSession)))
    }

    @Test fun trustedDevices() = snap {
        TrustedDevicesScreen(devices = emptyList())
    }

    @Test fun settings() = snap {
        SettingsScreen(UserSettings(displayName = "Sai's Pixel"))
    }
}
