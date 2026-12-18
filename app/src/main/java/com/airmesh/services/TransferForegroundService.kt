package com.airmesh.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.airmesh.MainActivity
import com.airmesh.core.common.Formatters
import com.airmesh.domain.repositories.TransferController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Starts/stops the transfer foreground service from app-scoped code. */
interface TransferServiceLauncher {
    fun onTransferActive()
    fun onTransferIdle()
}

class AndroidTransferServiceLauncher @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
) : TransferServiceLauncher {

    override fun onTransferActive() {
        val intent = Intent(context, TransferForegroundService::class.java)
        // Started from a user-initiated flow (send tap / offer acceptance),
        // which is a permitted foreground-service start.
        runCatching { context.startForegroundService(intent) }
    }

    override fun onTransferIdle() {
        runCatching {
            context.stopService(Intent(context, TransferForegroundService::class.java))
        }
    }
}

/**
 * Keeps an active transfer running while the app is backgrounded and shows
 * real progress from the app-scoped [TransferController] — the engine is
 * independent of any Compose screen, this service only surfaces it.
 *
 * The notification carries a Cancel action wired to the same cancellation
 * path as the in-app button. When the transfer reaches a terminal state the
 * service stops itself; a short completion/error notification is posted so
 * the outcome is visible without reopening the app.
 */
@AndroidEntryPoint
class TransferForegroundService : Service() {

    @Inject lateinit var transferController: TransferController

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observeJob: Job? = null
    private var sawActiveTransfer = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            transferController.cancelActive()
            return START_NOT_STICKY
        }
        ensureChannel()
        startForegroundWith(progressNotification())
        if (observeJob?.isActive != true) {
            observeJob = scope.launch {
                transferController.state.collect { state ->
                    when {
                        state.isTransferActive -> {
                            sawActiveTransfer = true
                            notifyProgress()
                        }
                        sawActiveTransfer && state.activeState?.isTerminal == true -> {
                            sawActiveTransfer = false
                            postOutcomeNotification()
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                        sawActiveTransfer -> {
                            sawActiveTransfer = false
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                        state.activeState?.isTerminal == true -> {
                            // Started after the transfer already ended.
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        observeJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWith(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notifyProgress() {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, progressNotification())
    }

    private fun progressNotification(): Notification {
        val state = transferController.state.value
        val progress = state.progress
        val title = when {
            state.currentFileName != null -> "Transferring ${state.currentFileName}"
            state.peerName != null -> "Transferring with ${state.peerName}"
            else -> "AirMesh transfer"
        }
        val text = if (progress != null && progress.totalBytes > 0) {
            "${progress.percent}% · ${Formatters.bytes(progress.bytesTransferred)} of " +
                Formatters.bytes(progress.totalBytes) +
                if (progress.bytesPerSecond > 0) {
                    " · ${Formatters.speed(progress.bytesPerSecond)}"
                } else {
                    ""
                }
        } else {
            "Preparing…"
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                cancelIntent(),
            )
        if (progress != null && progress.totalBytes > 0) {
            builder.setProgress(100, progress.percent, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun postOutcomeNotification() {
        val state = transferController.state.value
        val completed = state.activeState?.name == "COMPLETED"
        val title = if (completed) "Transfer complete" else "Transfer ended"
        val text = when {
            completed && state.peerName != null -> "Files exchanged with ${state.peerName}."
            completed -> "Files transferred and verified."
            state.errorMessage != null -> state.errorMessage
            else -> "The transfer did not complete."
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()
        getSystemService(NotificationManager::class.java)
            ?.notify(OUTCOME_NOTIFICATION_ID, notification)
    }

    private fun openAppIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelIntent(): PendingIntent {
        val intent = Intent(this, TransferForegroundService::class.java).apply {
            action = ACTION_CANCEL
        }
        return PendingIntent.getService(
            this, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "File transfers",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Progress and outcome of AirMesh file transfers"
                }
            )
        }
    }

    companion object {
        const val ACTION_CANCEL = "com.airmesh.action.CANCEL_TRANSFER"
        private const val CHANNEL_ID = "airmesh-transfers"
        private const val NOTIFICATION_ID = 4201
        private const val OUTCOME_NOTIFICATION_ID = 4202
    }
}
