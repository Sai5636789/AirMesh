package com.airmesh.data.transfer

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.airmesh.core.model.FileMetadata
import com.airmesh.core.transfer.DirectoryIncomingFileStore
import com.airmesh.core.transfer.IncomingFileStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.launch

/**
 * Android receiving storage. Bytes land in app-controlled cache staging
 * first; only verified files are published — to MediaStore Downloads
 * (`Download/AirMesh`) when the user preference allows, otherwise to the
 * app-specific Downloads directory. Publishing never overwrites: MediaStore
 * renames collisions, and the app-storage path uses unique names.
 * Received files are never executed or opened automatically.
 */
@Singleton
class AndroidIncomingFileStore @Inject constructor(
    @ApplicationContext private val context: Context,
    settings: com.airmesh.domain.repositories.SettingsRepository,
    dispatchers: com.airmesh.core.common.DispatcherProvider,
) : IncomingFileStore {

    private val staging = DirectoryIncomingFileStore(
        File(context.cacheDir, "airmesh-incoming")
    )

    /** Mirrors the user's save-to-downloads setting. */
    @Volatile var saveToDownloads: Boolean = true

    init {
        kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + dispatchers.io
        ).launch {
            settings.settings.collect { saveToDownloads = it.saveToDownloads }
        }
    }

    override fun availableBytes(): Long = try {
        StatFs(context.cacheDir.absolutePath).availableBytes
    } catch (e: IllegalArgumentException) {
        staging.availableBytes()
    }

    override fun beginFile(transferId: String, metadata: FileMetadata): OutputStream =
        staging.beginFile(transferId, metadata)

    override fun completeFile(transferId: String, metadata: FileMetadata): String {
        val stagedPath = staging.completeFile(transferId, metadata)
        val staged = File(stagedPath)
        try {
            return if (saveToDownloads) {
                publishToDownloads(staged, metadata)
            } else {
                publishToAppStorage(staged, metadata)
            }
        } finally {
            runCatching { staged.delete() }
        }
    }

    override fun discardFile(transferId: String, metadata: FileMetadata) =
        staging.discardFile(transferId, metadata)

    override fun discardTransfer(transferId: String) =
        staging.discardTransfer(transferId)

    private fun publishToDownloads(staged: File, metadata: FileMetadata): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, staged.name)
            put(MediaStore.Downloads.MIME_TYPE, metadata.mimeType)
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                "${Environment.DIRECTORY_DOWNLOADS}/AirMesh",
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("MediaStore refused the received file")
        try {
            val output = resolver.openOutputStream(uri)
                ?: throw IOException("Could not open the Downloads entry for writing")
            output.use { out -> copyBounded(staged, out) }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw IOException("Could not save ${metadata.fileName} to Downloads: ${e.message}", e)
        }
        return uri.toString()
    }

    private fun publishToAppStorage(staged: File, metadata: FileMetadata): String {
        val downloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: context.filesDir
        val targetDir = File(downloads, "AirMesh").apply { mkdirs() }
        val store = DirectoryIncomingFileStore(targetDir)
        // Reuse the collision-free naming by publishing through a staging
        // transfer inside the target directory.
        val transferId = "publish-${metadata.fileId}"
        store.beginFile(transferId, metadata).use { out -> copyBounded(staged, out) }
        return store.completeFile(transferId, metadata)
    }

    private fun copyBounded(source: File, output: OutputStream) {
        FileInputStream(source).use { input ->
            val buffer = ByteArray(COPY_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) output.write(buffer, 0, read)
            }
        }
        output.flush()
    }

    private companion object {
        const val COPY_BUFFER_SIZE = 64 * 1024
    }
}
