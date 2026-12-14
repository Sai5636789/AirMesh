package com.airmesh.presentation.history

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.EmptyState
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferSession
import com.airmesh.core.model.TransferState
import com.airmesh.domain.usecases.ClearHistoryUseCase
import com.airmesh.domain.usecases.ObserveHistoryUseCase
import com.airmesh.presentation.common.ScreenTitle
import com.airmesh.presentation.common.TransferRow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class HistoryFilter(val label: String) {
    ALL("All"), SENT("Sent"), RECEIVED("Received"), FAILED("Failed")
}

data class HistoryUiState(
    val filter: HistoryFilter = HistoryFilter.ALL,
    val sessions: List<TransferSession> = emptyList(),
)

@HiltViewModel
class HistoryViewModel @Inject constructor(
    observeHistory: ObserveHistoryUseCase,
    private val clearHistory: ClearHistoryUseCase,
) : ViewModel() {

    private val filter = MutableStateFlow(HistoryFilter.ALL)

    val state: StateFlow<HistoryUiState> = combine(
        observeHistory(),
        filter,
    ) { sessions, selected ->
        HistoryUiState(
            filter = selected,
            sessions = sessions.filter { session ->
                when (selected) {
                    HistoryFilter.ALL -> true
                    HistoryFilter.SENT -> session.direction == TransferDirection.SENT
                    HistoryFilter.RECEIVED -> session.direction == TransferDirection.RECEIVED
                    HistoryFilter.FAILED -> session.state == TransferState.FAILED ||
                        session.state == TransferState.CANCELLED ||
                        session.state == TransferState.REJECTED
                }
            },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HistoryUiState())

    fun setFilter(filter: HistoryFilter) {
        this.filter.value = filter
    }

    fun clear() {
        viewModelScope.launch { clearHistory() }
    }
}

@Composable
fun HistoryRoute(
    onOpenTransfer: (String) -> Unit,
    viewModel: HistoryViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    HistoryScreen(
        state = state,
        onFilterChange = viewModel::setFilter,
        onClearHistory = viewModel::clear,
        onOpenTransfer = onOpenTransfer,
    )
}

@Composable
fun HistoryScreen(
    state: HistoryUiState,
    onFilterChange: (HistoryFilter) -> Unit = {},
    onClearHistory: () -> Unit = {},
    onOpenTransfer: (String) -> Unit = {},
) {
    var showClearDialog by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                ScreenTitle("History", "Stored only on this device")
            }
            IconButton(onClick = { showClearDialog = true }) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = "Clear history")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HistoryFilter.entries.forEach { filter ->
                FilterChip(
                    selected = state.filter == filter,
                    onClick = { onFilterChange(filter) },
                    label = { Text(filter.label) },
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        AirMeshCard {
            if (state.sessions.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.History,
                    title = "Nothing here yet",
                    body = when (state.filter) {
                        HistoryFilter.ALL ->
                            "Completed, failed and cancelled transfers will be recorded here."
                        HistoryFilter.SENT -> "You have not sent any files yet."
                        HistoryFilter.RECEIVED -> "You have not received any files yet."
                        HistoryFilter.FAILED -> "No failed or cancelled transfers. Good."
                    },
                )
            } else {
                state.sessions.forEach { session ->
                    TransferRow(session, onClick = { onOpenTransfer(session.transferId) })
                }
            }
        }
        Spacer(Modifier.height(28.dp))
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear transfer history?") },
            text = {
                Text(
                    "This deletes the local record of past transfers. " +
                        "Files already saved on this device are not touched."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearDialog = false
                    onClearHistory()
                }) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) { Text("Keep") }
            },
        )
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun HistoryPreview() {
    AirMeshTheme { HistoryScreen(HistoryUiState()) }
}
