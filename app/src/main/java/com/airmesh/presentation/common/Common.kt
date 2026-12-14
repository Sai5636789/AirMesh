package com.airmesh.presentation.common

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.airmesh.core.common.Formatters
import com.airmesh.core.designsystem.AirMeshColors
import com.airmesh.core.designsystem.IconBadge
import com.airmesh.core.designsystem.StateChip
import com.airmesh.core.model.IntegrityStatus
import com.airmesh.core.model.TransferDirection
import com.airmesh.core.model.TransferSession

/** Returns (allGranted, request) for a permission set, rechecked on compose. */
@Composable
fun rememberPermissionRequest(
    permissions: List<String>,
    onResult: (Boolean) -> Unit,
): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val granted = permissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results -> onResult(results.values.all { it }) }
    val request = remember(permissions) { { launcher.launch(permissions.toTypedArray()) } }
    return granted to request
}

@Composable
fun TransferRow(
    session: TransferSession,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val title = session.files.firstOrNull()?.fileName
        ?: if (session.direction == TransferDirection.SENT) "Sent files" else "Received files"
    val fileCount = session.files.size
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(
            icon = if (session.direction == TransferDirection.SENT) {
                Icons.Filled.Upload
            } else {
                Icons.Filled.Download
            },
            description = if (session.direction == TransferDirection.SENT) "Sent" else "Received",
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                buildString {
                    append(session.peerName)
                    append(" · ")
                    append(Formatters.bytes(session.totalBytes))
                    if (fileCount > 1) append(" · $fileCount files")
                    append(" · ")
                    append(Formatters.dateTime(session.startedAtEpochMillis))
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (session.integrityStatus == IntegrityStatus.VERIFIED) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.VerifiedUser,
                        contentDescription = "Integrity verified",
                        tint = AirMeshColors.Success,
                        modifier = Modifier.padding(end = 4.dp),
                    )
                    Text(
                        "SHA-256 verified",
                        style = MaterialTheme.typography.labelSmall,
                        color = AirMeshColors.Success,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        StateChip(session.state)
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column {
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium)
        if (subtitle != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(18.dp))
    }
}
