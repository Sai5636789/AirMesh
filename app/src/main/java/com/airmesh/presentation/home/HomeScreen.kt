package com.airmesh.presentation.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshColors
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.EmptyState
import com.airmesh.core.designsystem.SectionHeader
import com.airmesh.core.designsystem.StatusDot
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.TransferSession
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.usecases.ObserveActiveTransfersUseCase
import com.airmesh.domain.usecases.ObserveRecentTransfersUseCase
import com.airmesh.domain.usecases.ObserveSettingsUseCase
import com.airmesh.presentation.common.ScreenTitle
import com.airmesh.presentation.common.TransferRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

data class HomeUiState(
    val displayName: String = "",
    val connectionState: ConnectionState = ConnectionState.IDLE,
    val peerName: String? = null,
    val pairingRequired: Boolean = false,
    val nearbyCount: Int? = null,
    val activeTransfers: List<TransferSession> = emptyList(),
    val recentTransfers: List<TransferSession> = emptyList(),
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    observeSettings: ObserveSettingsUseCase,
    observeActive: ObserveActiveTransfersUseCase,
    observeRecent: ObserveRecentTransfersUseCase,
    discovery: DiscoveryRepository,
) : ViewModel() {
    val state: StateFlow<HomeUiState> = combine(
        observeSettings(),
        observeActive(),
        observeRecent(),
        discovery.state,
    ) { settings, active, recent, discoveryState ->
        HomeUiState(
            displayName = settings.displayName,
            connectionState = discoveryState.connectionState,
            peerName = discoveryState.peerDisplayName ?: discoveryState.selectedPeer?.deviceName,
            pairingRequired = discoveryState.pairingRequired,
            // Only claim a nearby count when discovery has actually run.
            nearbyCount = if (discoveryState.connectionState == ConnectionState.IDLE) {
                null
            } else {
                discoveryState.peers.size
            },
            activeTransfers = active,
            recentTransfers = recent,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeUiState())
}

@Composable
fun HomeRoute(
    onSendFiles: () -> Unit,
    onReceiveFiles: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenTransfer: (String) -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    HomeScreen(state, onSendFiles, onReceiveFiles, onOpenHistory, onOpenTransfer)
}

@Composable
fun HomeScreen(
    state: HomeUiState,
    onSendFiles: () -> Unit = {},
    onReceiveFiles: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenTransfer: (String) -> Unit = {},
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        ScreenTitle("AirMesh", "Secure offline file transfer")

        AirMeshCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.PhoneAndroid,
                        contentDescription = "This device",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        state.displayName.ifBlank { "This device" },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        val connected = state.connectionState == ConnectionState.CONNECTED
                        StatusDot(
                            if (connected) AirMeshColors.Success
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            if (connected) "Connected" else "Not connected",
                        )
                        Text(
                            when (state.connectionState) {
                                ConnectionState.CONNECTED ->
                                    "Connected to ${state.peerName ?: "a nearby device"}" +
                                        if (state.pairingRequired) " · pairing required" else ""
                                ConnectionState.CONNECTING,
                                ConnectionState.GROUP_FORMED,
                                ConnectionState.SOCKET_CONNECTING,
                                ConnectionState.AUTHENTICATING ->
                                    "Connecting to ${state.peerName ?: "a nearby device"}…"
                                ConnectionState.DISCOVERING -> "Scanning for nearby devices…"
                                ConnectionState.DEVICE_FOUND ->
                                    "${state.nearbyCount ?: 0} nearby device(s) found"
                                ConnectionState.FAILED -> "Discovery needs attention"
                                else -> "Not connected"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onSendFiles, modifier = Modifier.weight(1f).height(52.dp)) {
                    Icon(Icons.Filled.Upload, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Send files", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = onReceiveFiles, modifier = Modifier.weight(1f).height(52.dp)) {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Receive", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Nearby", trailing = state.nearbyCount?.let { "$it found" })
        AirMeshCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (state.nearbyCount == null) Icons.Filled.WifiOff else Icons.Filled.Radar,
                    contentDescription = null,
                    tint = AirMeshColors.Cyan,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    when {
                        state.nearbyCount == null ->
                            "Open Nearby and scan to discover devices around you. " +
                                "No internet is needed — devices connect directly."
                        state.nearbyCount == 0 ->
                            "No nearby devices found yet. Make sure the other " +
                                "device has AirMesh open and Wi-Fi turned on."
                        else -> "${state.nearbyCount} device(s) nearby, ready to connect."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (state.activeTransfers.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            SectionHeader("Active transfers")
            AirMeshCard {
                state.activeTransfers.forEach { session ->
                    TransferRow(session, onClick = { onOpenTransfer(session.transferId) })
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Recent")
        AirMeshCard {
            if (state.recentTransfers.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.History,
                    title = "No transfers yet",
                    body = "Files you send or receive will appear here with " +
                        "their integrity verification status.",
                )
            } else {
                state.recentTransfers.forEach { session ->
                    TransferRow(session, onClick = { onOpenTransfer(session.transferId) })
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun HomePreview() {
    AirMeshTheme {
        Box(Modifier.background(MaterialTheme.colorScheme.background)) {
            HomeScreen(HomeUiState(displayName = "Sai's Pixel"))
        }
    }
}
