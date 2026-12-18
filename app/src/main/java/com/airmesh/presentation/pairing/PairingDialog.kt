package com.airmesh.presentation.pairing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.security.DeviceIdentity
import com.airmesh.domain.repositories.DiscoveryUiState
import com.airmesh.domain.repositories.PairingRequest
import com.airmesh.domain.usecases.ApprovePairingUseCase
import com.airmesh.domain.usecases.ObserveDiscoveryStateUseCase
import com.airmesh.domain.usecases.RejectPairingUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

@HiltViewModel
class PairingViewModel @Inject constructor(
    observeDiscoveryState: ObserveDiscoveryStateUseCase,
    private val approve: ApprovePairingUseCase,
    private val reject: RejectPairingUseCase,
) : ViewModel() {
    val state: StateFlow<DiscoveryUiState> = observeDiscoveryState()
    fun approve() = approve.invoke()
    fun reject() = reject.invoke()
}

/**
 * Global pairing-approval dialog. The connection is already encrypted, but
 * no file payload moves until the user confirms the pairing code matches
 * the code on the other device and taps Trust. Dismissing declines and
 * ends the session.
 */
@Composable
fun PairingHost(viewModel: PairingViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val request = state.pairingRequest ?: return
    PairingDialog(
        request = request,
        onApprove = viewModel::approve,
        onReject = viewModel::reject,
    )
}

@Composable
fun PairingDialog(
    request: PairingRequest,
    onApprove: () -> Unit = {},
    onReject: () -> Unit = {},
) {
    val haptics = LocalHapticFeedback.current
    AlertDialog(
        onDismissRequest = onReject,
        icon = {
            Icon(
                if (request.identityChanged) Icons.Filled.Warning
                else Icons.Filled.VerifiedUser,
                contentDescription = null,
                tint = if (request.identityChanged) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        },
        title = {
            Text(
                if (request.identityChanged) {
                    "Identity changed for ${request.peerName}"
                } else {
                    "Pair with ${request.peerName}?"
                }
            )
        },
        text = {
            Column {
                if (request.identityChanged) {
                    Text(
                        "This device uses a name you already trust, but its " +
                            "identity key is different. That can happen after " +
                            "a factory reset — or if another device is " +
                            "impersonating it. Only continue if you recognise " +
                            "the device in front of you.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                Text(
                    "Confirm this code matches the one shown on the other device:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    request.pairingCode,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Fingerprint",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    DeviceIdentity.formatFingerprint(request.fingerprint),
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Trusting pins this identity: future connections are " +
                        "authenticated automatically, and a changed key will " +
                        "always ask again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onApprove() }) {
                Text(if (request.identityChanged) "Re-pair and trust" else "Codes match — trust")
            }
        },
        dismissButton = {
            TextButton(onClick = onReject) { Text("Don't trust") }
        },
    )
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun PairingDialogPreview() {
    AirMeshTheme {
        PairingDialog(
            request = PairingRequest(
                peerName = "Pixel 9",
                fingerprint = "a1b2c3d4".repeat(8),
                pairingCode = "9f3a-77c1-04bd",
            )
        )
    }
}
