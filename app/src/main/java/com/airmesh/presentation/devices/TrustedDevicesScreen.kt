package com.airmesh.presentation.devices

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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.core.common.Formatters
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshColors
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.EmptyState
import com.airmesh.core.designsystem.IconBadge
import com.airmesh.core.model.TrustedDevice
import com.airmesh.domain.usecases.ObserveTrustedDevicesUseCase
import com.airmesh.domain.usecases.RemoveTrustedDeviceUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class TrustedDevicesViewModel @Inject constructor(
    observeTrustedDevices: ObserveTrustedDevicesUseCase,
    private val removeTrustedDevice: RemoveTrustedDeviceUseCase,
) : ViewModel() {
    val devices: StateFlow<List<TrustedDevice>> = observeTrustedDevices()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun remove(fingerprint: String) {
        viewModelScope.launch { removeTrustedDevice(fingerprint) }
    }
}

@Composable
fun TrustedDevicesRoute(
    onBack: () -> Unit,
    viewModel: TrustedDevicesViewModel = hiltViewModel(),
) {
    val devices by viewModel.devices.collectAsState()
    TrustedDevicesScreen(devices = devices, onBack = onBack, onRemove = viewModel::remove)
}

@Composable
fun TrustedDevicesScreen(
    devices: List<TrustedDevice>,
    onBack: () -> Unit = {},
    onRemove: (String) -> Unit = {},
) {
    var pendingRemoval by remember { mutableStateOf<TrustedDevice?>(null) }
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
            Column {
                Text("Trusted devices", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Devices whose identity you have verified through pairing",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        AirMeshCard {
            if (devices.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.VerifiedUser,
                    title = "No trusted devices",
                    body = "When you pair with a nearby device and verify its " +
                        "identity, it will be remembered here. Unknown devices " +
                        "always need your explicit approval first.",
                )
            } else {
                devices.forEach { device ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconBadge(
                            Icons.Filled.VerifiedUser,
                            "Trusted",
                            tint = AirMeshColors.Success,
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Fingerprint ${device.fingerprint.take(16)}…",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Paired ${Formatters.dateTime(device.pairedAtEpochMillis)}" +
                                    (device.lastConnectedAtEpochMillis?.let {
                                        " · Last connected ${Formatters.dateTime(it)}"
                                    } ?: ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { pendingRemoval = device }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Remove trust for ${device.displayName}",
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }

    pendingRemoval?.let { device ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("Remove trust?") },
            text = {
                Text(
                    "${device.displayName} will need to pair again before it " +
                        "can exchange files with this device."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onRemove(device.fingerprint)
                    pendingRemoval = null
                }) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) { Text("Keep") }
            },
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun TrustedDevicesPreview() {
    AirMeshTheme { TrustedDevicesScreen(devices = emptyList()) }
}
