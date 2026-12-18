package com.airmesh.presentation.transfer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.airmesh.core.common.Formatters
import com.airmesh.domain.repositories.IncomingOffer
import com.airmesh.domain.usecases.AcceptIncomingTransferUseCase
import com.airmesh.domain.usecases.ObserveTransferStateUseCase
import com.airmesh.domain.usecases.RejectIncomingTransferUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import com.airmesh.domain.repositories.TransferUiState

@HiltViewModel
class IncomingOfferViewModel @Inject constructor(
    observeTransferState: ObserveTransferStateUseCase,
    private val accept: AcceptIncomingTransferUseCase,
    private val reject: RejectIncomingTransferUseCase,
) : ViewModel() {
    val state: StateFlow<TransferUiState> = observeTransferState()
    fun accept() = accept.invoke()
    fun reject() = reject.invoke()
}

/**
 * Global incoming-transfer consent dialog. Nothing is received until the
 * user taps Accept; Reject (or dismissing) declines and tells the peer.
 */
@Composable
fun IncomingOfferHost(
    onAccepted: (String) -> Unit,
    viewModel: IncomingOfferViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val offer = state.incomingOffer ?: return
    IncomingOfferDialog(
        offer = offer,
        onAccept = {
            viewModel.accept()
            onAccepted(offer.transferId)
        },
        onReject = viewModel::reject,
    )
}

@Composable
fun IncomingOfferDialog(
    offer: IncomingOffer,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    AlertDialog(
        onDismissRequest = onReject,
        icon = { Icon(Icons.Filled.Download, contentDescription = null) },
        title = { Text("${offer.peerName} wants to send you files") },
        text = {
            Column {
                Text(
                    "${offer.files.size} file(s) · ${Formatters.bytes(offer.totalBytes)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                offer.files.take(MAX_LISTED_FILES).forEach { file ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    ) {
                        Text(
                            file.fileName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            Formatters.bytes(file.fileSize),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (offer.files.size > MAX_LISTED_FILES) {
                    Text(
                        "and ${offer.files.size - MAX_LISTED_FILES} more",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Files are verified with SHA-256 before they are saved. " +
                        "Nothing is received until you accept.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onAccept() }) { Text("Accept") }
        },
        dismissButton = {
            TextButton(onClick = onReject) { Text("Reject") }
        },
    )
}

private const val MAX_LISTED_FILES = 6
