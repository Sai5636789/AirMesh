package com.airmesh.presentation.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.core.common.Formatters
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshColors
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.EmptyState
import com.airmesh.core.designsystem.SectionHeader
import com.airmesh.core.designsystem.StateChip
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferSession
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.domain.usecases.CancelTransferUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TransferViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    repository: TransferHistoryRepository,
    private val cancelTransfer: CancelTransferUseCase,
    observeTransferState: com.airmesh.domain.usecases.ObserveTransferStateUseCase,
) : ViewModel() {
    private val transferId: String = savedStateHandle.get<String>("transferId") ?: ""

    val session: StateFlow<TransferSession?> = repository.observeSession(transferId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Live engine state; overlaid on the persisted record while active. */
    val liveState: StateFlow<com.airmesh.domain.repositories.TransferUiState> =
        observeTransferState()

    fun cancel() {
        viewModelScope.launch { cancelTransfer(transferId) }
    }
}

@Composable
fun TransferRoute(
    onBack: () -> Unit,
    viewModel: TransferViewModel = hiltViewModel(),
) {
    val session by viewModel.session.collectAsState()
    val live by viewModel.liveState.collectAsState()
    val liveForThis = live.takeIf { it.activeTransferId == session?.transferId }
    TransferScreen(
        session = session,
        liveProgress = liveForThis?.progress,
        liveState = liveForThis?.activeState,
        currentFileName = liveForThis?.currentFileName,
        onBack = onBack,
        onCancel = viewModel::cancel,
    )
}

@Composable
fun TransferScreen(
    session: TransferSession?,
    liveProgress: com.airmesh.core.model.TransferProgress? = null,
    liveState: com.airmesh.core.model.TransferState? = null,
    currentFileName: String? = null,
    onBack: () -> Unit = {},
    onCancel: () -> Unit = {},
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Transfer", style = MaterialTheme.typography.headlineMedium)
        }
        Spacer(Modifier.height(18.dp))

        if (session == null) {
            AirMeshCard {
                EmptyState(
                    icon = Icons.Filled.SwapHoriz,
                    title = "No transfer selected",
                    body = "Start a transfer from Home, or open one from your history.",
                )
            }
        } else {
            val progress = liveProgress ?: session.progress
            val displayState = liveState ?: session.state
            AirMeshCard {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            if (session.direction == TransferDirection.SENT) {
                                "Sending to ${session.peerName}"
                            } else {
                                "Receiving from ${session.peerName}"
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Text(
                            "${session.files.size} file(s) · ${Formatters.bytes(session.totalBytes)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    StateChip(displayState)
                }
                Spacer(Modifier.height(20.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Text(
                        "${progress.percent}%",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "${Formatters.bytes(progress.bytesTransferred)} of " +
                            Formatters.bytes(progress.totalBytes),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().height(8.dp)
                        .semantics { contentDescription = "Transfer progress ${progress.percent} percent" },
                    color = AirMeshColors.Cyan,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    DetailStat("Speed", Formatters.speed(progress.bytesPerSecond))
                    DetailStat("Remaining", Formatters.eta(progress.etaSeconds))
                    DetailStat("Duration", Formatters.duration(session.durationMillis))
                }
                if (session.integrityStatus == IntegrityStatus.VERIFIED) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Filled.VerifiedUser,
                            contentDescription = null,
                            tint = AirMeshColors.Success,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "SHA-256 integrity verified",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AirMeshColors.Success,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                currentFileName?.let { name ->
                    if (!displayState.isTerminal) {
                        Spacer(Modifier.height(14.dp))
                        Text(
                            "Current file: $name",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                session.errorMessage?.let { error ->
                    Spacer(Modifier.height(14.dp))
                    Text(
                        error,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (session.files.isNotEmpty()) {
                Spacer(Modifier.height(24.dp))
                SectionHeader("Files")
                AirMeshCard {
                    session.files.forEach { file ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                file.fileName,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                Formatters.bytes(file.fileSize),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            if (!displayState.isTerminal) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onCancel,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                ) {
                    Icon(Icons.Filled.Cancel, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Cancel transfer", fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun DetailStat(label: String, value: String) {
    Column {
        Text(
            label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(3.dp))
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun TransferPreview() {
    AirMeshTheme { TransferScreen(session = null) }
}
