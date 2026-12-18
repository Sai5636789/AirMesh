package com.airmesh

import android.app.Application
import com.airmesh.domain.repositories.TransferHistoryRepository
import com.airmesh.services.MaintenanceWorker
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@HiltAndroidApp
class AirMeshApplication : Application() {

    @Inject lateinit var history: TransferHistoryRepository

    override fun onCreate() {
        super.onCreate()
        // Deferred maintenance (abandoned staging cleanup) only; transfers
        // run in the foreground service, never in WorkManager.
        MaintenanceWorker.schedule(this)
        // Recovery: a transfer left non-terminal by process death did not
        // complete. Mark it failed honestly; resumption is not supported,
        // the user restarts the transfer from the beginning.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { history.failStaleActiveSessions() }
        }
    }
}
