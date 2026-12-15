package com.airmesh.presentation.discovery

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.core.common.PermissionManager
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshColors
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.EmptyState
import com.airmesh.core.designsystem.IconBadge
import com.airmesh.core.designsystem.SectionHeader
import com.airmesh.core.model.ConnectionState
import com.airmesh.core.model.Device
import com.airmesh.domain.repositories.DiscoveryRepository
import com.airmesh.domain.repositories.DiscoveryUiState
import com.airmesh.domain.repositories.TrustedDeviceRepository
import com.airmesh.presentation.common.ScreenTitle
import com.airmesh.presentation.common.rememberPermissionRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import kotlin.math.cos
import kotlin.math.sin

@HiltViewModel
class NearbyViewModel @Inject constructor(
    private val discovery: DiscoveryRepository,
    trustedDevices: TrustedDeviceRepository,
) : ViewModel() {

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events

    val state: StateFlow<DiscoveryUiState> = combine(
        discovery.state,
        trustedDevices.observeTrustedDevices(),
    ) { discoveryState, trusted ->
        // Trusted marking by display name is display-only here; cryptographic
        // identity binding arrives with authenticated pairing. A peer is
        // never treated as trusted for security decisions by name alone.
        val trustedNames = trusted.map { it.displayName }.toSet()
        discoveryState.copy(
            peers = discoveryState.peers.map { it.copy(isTrusted = it.deviceName in trustedNames) }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DiscoveryUiState())

    fun startScan() = discovery.startDiscovery()
    fun stopScan() = discovery.stopDiscovery()
    fun connect(device: Device) = discovery.connect(device)
    fun disconnect() = discovery.disconnect()
    fun onPermissionDenied() {
        _events.tryEmit("Discovery permission denied — AirMesh cannot find nearby devices without it.")
    }
}

@Composable
fun NearbyRoute(viewModel: NearbyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    var permissionDenied by remember { mutableStateOf(false) }
    var pendingDevice by remember { mutableStateOf<Device?>(null) }
    val (granted, request) = rememberPermissionRequest(
        PermissionManager.discoveryPermissions()
    ) { allGranted ->
        if (allGranted) {
            permissionDenied = false
            val device = pendingDevice
            pendingDevice = null
            if (device != null) viewModel.connect(device) else viewModel.startScan()
        } else {
            permissionDenied = true
            pendingDevice = null
            viewModel.onPermissionDenied()
        }
    }
    NearbyScreen(
        state = state,
        permissionGranted = granted,
        permissionDenied = permissionDenied,
        onScanClick = { if (granted) viewModel.startScan() else request() },
        onStopClick = viewModel::stopScan,
        onConnectClick = { device ->
            if (granted) viewModel.connect(device) else {
                pendingDevice = device
                request()
            }
        },
        onDisconnectClick = viewModel::disconnect,
    )
}

@Composable
fun NearbyScreen(
    state: DiscoveryUiState,
    permissionGranted: Boolean = true,
    permissionDenied: Boolean = false,
    onScanClick: () -> Unit = {},
    onStopClick: () -> Unit = {},
    onConnectClick: (Device) -> Unit = {},
    onDisconnectClick: () -> Unit = {},
) {
    val scanning = state.connectionState == ConnectionState.DISCOVERING
    val busy = state.isBusyConnecting
    val connected = state.isConnected
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        ScreenTitle("Nearby", "Devices connect directly over Wi-Fi Direct — no internet needed")

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            RadarIndicator(active = scanning)
        }
        Spacer(Modifier.height(14.dp))

        Text(
            when {
                !state.wifiDirectSupported -> "Wi-Fi Direct is not supported on this device."
                !state.wifiEnabled -> "Wi-Fi is turned off. Turn it on to discover nearby devices."
                connected -> "Connected to ${state.peerDisplayName ?: state.selectedPeer?.deviceName ?: "nearby device"}" +
                    if (state.pairingRequired) " · pairing required before transfer" else ""
                state.connectionState == ConnectionState.CONNECTING ->
                    "Connecting to ${state.selectedPeer?.deviceName ?: "device"}…"
                state.connectionState == ConnectionState.GROUP_FORMED ->
                    "Group formed — opening the secure channel…"
                state.connectionState == ConnectionState.SOCKET_CONNECTING ->
                    "Opening connection to ${state.selectedPeer?.deviceName ?: "device"}…"
                state.connectionState == ConnectionState.AUTHENTICATING ->
                    "Negotiating protocol with ${state.selectedPeer?.deviceName ?: "device"}…"
                state.connectionState == ConnectionState.DISCONNECTING -> "Disconnecting…"
                scanning -> "Scanning for nearby devices…"
                state.peers.isNotEmpty() -> "${state.peers.size} device(s) nearby"
                state.connectionState == ConnectionState.FAILED ->
                    state.errorMessage ?: "Discovery failed."
                state.connectionState == ConnectionState.DISCONNECTED ->
                    state.errorMessage ?: "Disconnected"
                else -> "Ready to scan"
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(16.dp))

        if (scanning) {
            OutlinedButton(
                onClick = onStopClick,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Stop scanning", fontWeight = FontWeight.SemiBold)
            }
        } else {
            Button(
                onClick = onScanClick,
                enabled = state.wifiDirectSupported && !busy && !connected,
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Icon(Icons.Filled.Radar, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Scan for devices", fontWeight = FontWeight.SemiBold)
            }
        }

        if (busy || connected) {
            Spacer(Modifier.height(14.dp))
            AirMeshCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    } else {
                        Icon(Icons.Filled.Wifi, contentDescription = null, tint = AirMeshColors.Success)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            state.peerDisplayName ?: state.selectedPeer?.deviceName ?: "Nearby device",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            when {
                                connected && state.pairingRequired ->
                                    "Protocol session established. Authenticated pairing is required before files can transfer."
                                connected -> "Connected over Wi-Fi Direct."
                                state.isGroupOwner -> "This device is the group owner."
                                else -> "Wi-Fi Direct connection in progress."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(onClick = onDisconnectClick) {
                        Icon(Icons.Filled.LinkOff, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (connected) "Disconnect" else "Cancel")
                    }
                }
            }
        }

        if (!permissionGranted || permissionDenied) {
            Spacer(Modifier.height(14.dp))
            AirMeshCard {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.Lock, contentDescription = null, tint = AirMeshColors.Warning)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        PermissionManager.discoveryRationale() +
                            if (permissionDenied) {
                                " The permission was denied — tap Scan to try again, " +
                                    "or grant it in system Settings."
                            } else {
                                " Tap Scan and AirMesh will ask for it."
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Devices", trailing = if (state.peers.isEmpty()) null else "${state.peers.size}")
        AirMeshCard {
            if (state.peers.isEmpty()) {
                EmptyState(
                    icon = if (scanning) Icons.Filled.Radar else Icons.Filled.WifiOff,
                    title = if (scanning) "Looking around…" else "No devices yet",
                    body = if (scanning) {
                        "Devices with AirMesh open nearby will appear here."
                    } else {
                        "Tap Scan for devices. The other device needs AirMesh " +
                            "open with Wi-Fi turned on."
                    },
                )
            } else {
                state.peers.forEach { device -> DeviceRow(device, state, onConnectClick) }
            }
        }
        Spacer(Modifier.height(28.dp))
    }
}

@Composable
private fun DeviceRow(
    device: Device,
    state: DiscoveryUiState,
    onConnectClick: (Device) -> Unit,
) {
    val isSelected = state.selectedPeer?.deviceAddress == device.deviceAddress
    val canConnect = !state.isBusyConnecting && !state.isConnected &&
        device.status in setOf(Device.DeviceStatus.AVAILABLE, Device.DeviceStatus.INVITED)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(Icons.Filled.PhoneAndroid, "Nearby device")
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(device.deviceName, style = MaterialTheme.typography.titleMedium)
                if (device.isTrusted) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Filled.VerifiedUser,
                        contentDescription = "Trusted device",
                        tint = AirMeshColors.Success,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Text(
                buildString {
                    append(
                        when (device.status) {
                            Device.DeviceStatus.AVAILABLE -> "Available"
                            Device.DeviceStatus.INVITED -> "Invited"
                            Device.DeviceStatus.CONNECTED -> "Connected"
                            Device.DeviceStatus.FAILED -> "Connection failed"
                            Device.DeviceStatus.UNAVAILABLE -> "Unavailable"
                        }
                    )
                    if (device.isGroupOwner) append(" · Group owner")
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(onClick = { onConnectClick(device) }, enabled = canConnect) {
            Text(
                when {
                    isSelected && state.isConnected -> "Connected"
                    isSelected && state.isBusyConnecting -> "Connecting…"
                    else -> "Connect"
                }
            )
        }
    }
}

@Composable
private fun RadarIndicator(active: Boolean) {
    val transition = rememberInfiniteTransition(label = "radar")
    val sweep by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "sweep",
    )
    val ringColor = MaterialTheme.colorScheme.outlineVariant
    val accent = AirMeshColors.Cyan
    Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(168.dp)) {
            val center = Offset(size.width / 2, size.height / 2)
            listOf(0.32f, 0.62f, 0.92f).forEach { fraction ->
                drawCircle(
                    color = ringColor,
                    radius = size.minDimension / 2 * fraction,
                    center = center,
                    style = Stroke(width = 1.5f),
                )
            }
            if (active) {
                val angle = Math.toRadians(sweep.toDouble())
                val radius = size.minDimension / 2 * 0.92f
                drawLine(
                    color = accent,
                    start = center,
                    end = Offset(
                        center.x + (radius * cos(angle)).toFloat(),
                        center.y + (radius * sin(angle)).toFloat(),
                    ),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(color = accent, radius = 7f, center = center)
        }
        if (active) {
            CircularProgressIndicator(
                modifier = Modifier.size(34.dp),
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.dp,
            )
        } else {
            Icon(
                Icons.Filled.Radar,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp),
            )
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun NearbyPreview() {
    AirMeshTheme {
        NearbyScreen(
            state = DiscoveryUiState(
                connectionState = ConnectionState.DISCOVERING,
            )
        )
    }
}
