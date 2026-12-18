package com.airmesh.services

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Deferred maintenance only: removes abandoned receiving-staging files left
 * behind by interrupted transfers or process death. WorkManager is never
 * used to run transfers themselves — that is the foreground service's job.
 */
class MaintenanceWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching {
            val staging = File(applicationContext.cacheDir, STAGING_DIR)
            TempFileCleanup.deleteAbandoned(
                root = staging,
                nowMillis = System.currentTimeMillis(),
                maxAgeMillis = MAX_AGE_MILLIS,
            )
        }.fold(
            onSuccess = { Result.success() },
            onFailure = { Result.retry() },
        )
    }

    companion object {
        const val STAGING_DIR = "airmesh-incoming"
        const val MAX_AGE_MILLIS: Long = 24L * 60 * 60 * 1000
        private const val WORK_NAME = "airmesh-maintenance"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<MaintenanceWorker>(
                1, TimeUnit.DAYS,
            ).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}

/** Pure cleanup logic, unit-tested on the JVM. */
object TempFileCleanup {

    /**
     * Deletes files under [root] older than [maxAgeMillis] and prunes empty
     * directories. Symlinks are never followed outside [root]: a link whose
     * canonical target escapes the root is removed as a link, its target is
     * left untouched. Returns the number of files deleted.
     */
    fun deleteAbandoned(root: File, nowMillis: Long, maxAgeMillis: Long): Int {
        if (!root.isDirectory) return 0
        val rootPath = root.canonicalPath
        var deleted = 0
        root.walkBottomUp().forEach { file ->
            if (file == root) return@forEach
            val canonical = runCatching { file.canonicalPath }.getOrNull()
            val insideRoot = canonical != null &&
                (canonical == rootPath || canonical.startsWith(rootPath + File.separator))
            when {
                file.isDirectory -> {
                    if (insideRoot && file.listFiles()?.isEmpty() == true) file.delete()
                }
                !insideRoot -> {
                    // Link escaping the staging root: remove the link only.
                    if (file.delete()) deleted++
                }
                nowMillis - file.lastModified() > maxAgeMillis -> {
                    if (file.delete()) deleted++
                }
            }
        }
        return deleted
    }
}
