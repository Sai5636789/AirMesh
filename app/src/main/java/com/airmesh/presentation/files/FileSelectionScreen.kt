package com.airmesh.presentation.files

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.core.common.Formatters
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.EmptyState
import com.airmesh.core.designsystem.IconBadge
import com.airmesh.core.designsystem.SectionHeader
import com.airmesh.core.model.FileMetadata
import com.airmesh.domain.repositories.SelectedFilesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class FileSelectionUiState(
    val files: List<FileMetadata> = emptyList(),
    val isLoading: Boolean = false,
    val isConnected: Boolean = false,
    val peerName: String? = null,
    val payloadAllowed: Boolean = false,
    val transferError: String? = null,
    val isTransferActive: Boolean = false,
) {
    val totalBytes: Long get() = files.sumOf { it.fileSize.coerceAtLeast(0L) }
    val hasUnknownSize: Boolean get() = files.any { it.fileSize < 0 }
}

@HiltViewModel
class FileSelectionViewModel @Inject constructor(
    private val selectedFiles: SelectedFilesRepository,
    discovery: com.airmesh.domain.repositories.DiscoveryRepository,
    observeTransferState: com.airmesh.domain.usecases.ObserveTransferStateUseCase,
    private val sendFiles: com.airmesh.domain.usecases.SendFilesUseCase,
) : ViewModel() {

    private val _state = MutableStateFlow(FileSelectionUiState())
    val state: StateFlow<FileSelectionUiState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events

    init {
        viewModelScope.launch {
            discovery.state.collect { discoveryState ->
                _state.update {
                    it.copy(
                        isConnected = discoveryState.isConnected,
                        peerName = discoveryState.peerDisplayName
                            ?: discoveryState.selectedPeer?.deviceName,
                    )
                }
            }
        }
        viewModelScope.launch {
            observeTransferState().collect { transfer ->
                _state.update {
                    it.copy(
                        payloadAllowed = transfer.payloadAllowed,
                        transferError = transfer.errorMessage,
                        isTransferActive = transfer.isTransferActive,
                    )
                }
            }
        }
    }

    /** Starts the send; returns the transfer ID to navigate to, if started. */
    fun send(): String? = sendFiles(_state.value.files)

    fun onFilesPicked(uris: List<String>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val described = selectedFiles.describe(uris)
            _state.update { current ->
                val existing = current.files.map { it.sourceUri }.toSet()
                current.copy(
                    files = current.files + described.filter { it.sourceUri !in existing },
                    isLoading = false,
                )
            }
            if (described.size < uris.size) {
                _events.tryEmit("Some files could not be read and were skipped.")
            }
        }
    }

    fun remove(fileId: String) {
        _state.update { it.copy(files = it.files.filterNot { f -> f.fileId == fileId }) }
    }

    fun clear() {
        _state.update { it.copy(files = emptyList()) }
    }
}

@Composable
fun FileSelectionRoute(
    onBack: () -> Unit,
    onChooseDevice: () -> Unit,
    onTransferStarted: (String) -> Unit = {},
    viewModel: FileSelectionViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        // Keep read access across process death where the provider allows it.
        uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        viewModel.onFilesPicked(uris.map { it.toString() })
    }
    FileSelectionScreen(
        state = state,
        onBack = onBack,
        onPickFiles = { picker.launch(arrayOf("*/*")) },
        onRemove = viewModel::remove,
        onClear = viewModel::clear,
        onChooseDevice = onChooseDevice,
        onSend = { viewModel.send()?.let(onTransferStarted) },
    )
}

@Composable
fun FileSelectionScreen(
    state: FileSelectionUiState,
    onBack: () -> Unit = {},
    onPickFiles: () -> Unit = {},
    onRemove: (String) -> Unit = {},
    onClear: () -> Unit = {},
    onChooseDevice: () -> Unit = {},
    onSend: () -> Unit = {},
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
            Column {
                Text("Select files", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Documents, images, video and audio — picked through the system file picker",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        Button(onClick = onPickFiles, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Icon(Icons.Filled.FolderOpen, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                if (state.files.isEmpty()) "Choose files" else "Add more files",
                fontWeight = FontWeight.SemiBold,
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader(
            "Selected",
            trailing = if (state.files.isEmpty()) null
            else "${state.files.size} · ${Formatters.bytes(state.totalBytes)}" +
                if (state.hasUnknownSize) "+" else "",
        )
        AirMeshCard {
            if (state.files.isEmpty()) {
                EmptyState(
                    icon = Icons.Filled.FolderOpen,
                    title = "Nothing selected",
                    body = "Choose files to see their real names, types and sizes here.",
                )
            } else {
                state.files.forEach { file ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconBadge(fileIcon(file.mimeType), file.mimeType)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                file.fileName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${file.mimeType} · " +
                                    if (file.fileSize >= 0) Formatters.bytes(file.fileSize)
                                    else "Size unknown",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onRemove(file.fileId) }) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove ${file.fileName}")
                        }
                    }
                }
            }
        }

        if (state.files.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            when {
                state.isConnected && state.payloadAllowed -> {
                    Button(
                        onClick = onSend,
                        enabled = !state.isTransferActive,
                        modifier = Modifier.fillMaxWidth().height(52.dp),
                    ) {
                        Text(
                            "Send to ${state.peerName ?: "connected device"}",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                state.isConnected -> {
                    AirMeshCard {
                        Text(
                            "Connected to ${state.peerName ?: "a nearby device"}, " +
                                "but pairing is required before files can transfer.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Authenticated pairing arrives with the security milestone; " +
                                "AirMesh never sends files over an unauthenticated session.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                else -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = onChooseDevice,
                            modifier = Modifier.weight(1f).height(52.dp),
                        ) {
                            Text("Choose a device", fontWeight = FontWeight.SemiBold)
                        }
                        IconButton(onClick = onClear, modifier = Modifier.height(52.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear selection")
                        }
                    }
                }
            }
            state.transferError?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Files are only sent after the receiving device explicitly accepts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(28.dp))
    }
}

private fun fileIcon(mimeType: String) = when {
    mimeType.startsWith("image/") -> Icons.Filled.Image
    mimeType.startsWith("video/") -> Icons.Filled.Movie
    mimeType.startsWith("audio/") -> Icons.Filled.AudioFile
    else -> Icons.Filled.Description
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun FileSelectionPreview() {
    AirMeshTheme { FileSelectionScreen(FileSelectionUiState()) }
}
