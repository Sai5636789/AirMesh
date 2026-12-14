package com.airmesh.presentation.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.airmesh.BuildConfig
import com.airmesh.core.common.PermissionManager
import com.airmesh.core.designsystem.AirMeshCard
import com.airmesh.core.designsystem.AirMeshTheme
import com.airmesh.core.designsystem.SectionHeader
import com.airmesh.core.designsystem.ThemePreference
import com.airmesh.domain.repositories.UserSettings
import com.airmesh.domain.usecases.ClearHistoryUseCase
import com.airmesh.domain.usecases.ObserveSettingsUseCase
import com.airmesh.domain.usecases.UpdateSettingsUseCase
import com.airmesh.presentation.common.ScreenTitle
import com.airmesh.presentation.common.rememberPermissionRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    observeSettings: ObserveSettingsUseCase,
    private val updateSettings: UpdateSettingsUseCase,
    private val clearHistory: ClearHistoryUseCase,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = observeSettings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserSettings())

    fun setDisplayName(name: String) = viewModelScope.launch { updateSettings.displayName(name) }
    fun setTheme(theme: ThemePreference) = viewModelScope.launch { updateSettings.theme(theme) }
    fun setNotifications(enabled: Boolean) =
        viewModelScope.launch { updateSettings.notifications(enabled) }
    fun setDiscovery(enabled: Boolean) =
        viewModelScope.launch { updateSettings.discovery(enabled) }
    fun setSaveToDownloads(enabled: Boolean) =
        viewModelScope.launch { updateSettings.saveToDownloads(enabled) }
    fun clearHistory() = viewModelScope.launch { clearHistory.invoke() }
}

@Composable
fun SettingsRoute(
    onOpenTrustedDevices: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsState()
    val (_, requestNotifications) = rememberPermissionRequest(
        PermissionManager.notificationPermissions()
    ) { granted ->
        // Persist the preference only when the system will honour it, or
        // when turning notifications off.
        if (granted) viewModel.setNotifications(true)
    }
    SettingsScreen(
        settings = settings,
        onDisplayNameChange = viewModel::setDisplayName,
        onThemeChange = viewModel::setTheme,
        onNotificationsChange = { enabled ->
            if (enabled && PermissionManager.notificationPermissions().isNotEmpty()) {
                requestNotifications()
            } else {
                viewModel.setNotifications(enabled)
            }
        },
        onDiscoveryChange = viewModel::setDiscovery,
        onSaveToDownloadsChange = viewModel::setSaveToDownloads,
        onClearHistory = viewModel::clearHistory,
        onOpenTrustedDevices = onOpenTrustedDevices,
    )
}

@Composable
fun SettingsScreen(
    settings: UserSettings,
    onDisplayNameChange: (String) -> Unit = {},
    onThemeChange: (ThemePreference) -> Unit = {},
    onNotificationsChange: (Boolean) -> Unit = {},
    onDiscoveryChange: (Boolean) -> Unit = {},
    onSaveToDownloadsChange: (Boolean) -> Unit = {},
    onClearHistory: () -> Unit = {},
    onOpenTrustedDevices: () -> Unit = {},
) {
    var nameDraft by remember(settings.displayName) { mutableStateOf(settings.displayName) }
    var showClearDialog by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        ScreenTitle("Settings", "Everything stays on this device")

        SectionHeader("Device")
        AirMeshCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Display name", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Shown to nearby devices when you scan or connect",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = nameDraft,
                onValueChange = { nameDraft = it },
                label = { Text("Device name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (nameDraft.trim() != settings.displayName) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { onDisplayNameChange(nameDraft) }) {
                    Text("Save name")
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Appearance")
        AirMeshCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.DarkMode, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text("Theme", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(8.dp))
            ThemePreference.entries.forEach { theme ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(
                            selected = settings.theme == theme,
                            role = Role.RadioButton,
                        ) { onThemeChange(theme) }
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = settings.theme == theme,
                        onClick = { onThemeChange(theme) },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        when (theme) {
                            ThemePreference.SYSTEM -> "Follow system"
                            ThemePreference.LIGHT -> "Light"
                            ThemePreference.DARK -> "Dark"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Transfers")
        AirMeshCard {
            ToggleRow(
                icon = Icons.Filled.Notifications,
                title = "Transfer notifications",
                body = "Progress and completion alerts while transfers run",
                checked = settings.notificationsEnabled,
                onCheckedChange = onNotificationsChange,
            )
            ToggleRow(
                icon = Icons.Filled.Radar,
                title = "Allow discovery",
                body = "Let this device be found by nearby AirMesh devices",
                checked = settings.discoveryEnabled,
                onCheckedChange = onDiscoveryChange,
            )
            ToggleRow(
                icon = Icons.Filled.Download,
                title = "Save to Downloads",
                body = "Verified received files go to the Downloads folder",
                checked = settings.saveToDownloads,
                onCheckedChange = onSaveToDownloadsChange,
            )
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Security")
        AirMeshCard {
            Row(
                Modifier.fillMaxWidth().clickable { onOpenTrustedDevices() }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Trusted devices", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Manage verified peer identities",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Open trusted devices",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.Top) {
                Icon(Icons.Filled.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(
                    "Files are never transferred without the receiver's explicit " +
                        "acceptance, and integrity is checked with SHA-256. " +
                        "Device identity keys are protected by the Android Keystore.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        SectionHeader("Data")
        AirMeshCard {
            Row(
                Modifier.fillMaxWidth().clickable { showClearDialog = true }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.DeleteSweep,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Clear transfer history", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Deletes local transfer records only",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "AirMesh ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(28.dp))
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear transfer history?") },
            text = { Text("This deletes the local record of past transfers. Saved files are not touched.") },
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

@Composable
private fun ToggleRow(
    icon: ImageVector,
    title: String,
    body: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0B1220)
@Composable
private fun SettingsPreview() {
    AirMeshTheme { SettingsScreen(UserSettings(displayName = "Sai's Pixel")) }
}
