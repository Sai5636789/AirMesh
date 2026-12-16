package com.airmesh.core.transfer

import com.airmesh.core.common.FileMetadataValidator
import com.airmesh.core.model.FileMetadata
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Where received bytes land. Bytes are written to app-controlled temporary
 * storage first and only published ([completeFile]) after size and SHA-256
 * verification; a failed or cancelled file is discarded and never presented
 * as received. Peer-provided names are sanitised before touching the
 * filesystem, and publishing never overwrites an existing file.
 */
interface IncomingFileStore {

    /** Bytes that can still be written, for pre-acceptance storage checks. */
    fun availableBytes(): Long

    /**
     * Opens the temporary sink for one incoming file. The caller writes
     * exactly the offered bytes, closes the stream, then calls
     * [completeFile] (after verification) or [discardFile].
     */
    fun beginFile(transferId: String, metadata: FileMetadata): OutputStream

    /**
     * Publishes a verified temporary file to its final location and returns
     * a locator for it (filesystem path or content URI, by implementation).
     */
    fun completeFile(transferId: String, metadata: FileMetadata): String

    /** Removes temporary data for one file. Safe to call repeatedly. */
    fun discardFile(transferId: String, metadata: FileMetadata)

    /** Removes all temporary data for a transfer. Safe to call repeatedly. */
    fun discardTransfer(transferId: String)
}

/**
 * Filesystem implementation: temporary files under `<root>/.incoming/`,
 * published files under `<root>/` with collision-free names. Used directly
 * in JVM tests and as the staging layer under the Android MediaStore store.
 */
class DirectoryIncomingFileStore(
    private val root: File,
    private val availableBytesOverride: (() -> Long)? = null,
) : IncomingFileStore {

    override fun availableBytes(): Long =
        availableBytesOverride?.invoke() ?: root.usableSpace

    override fun beginFile(transferId: String, metadata: FileMetadata): OutputStream {
        val temp = tempFile(transferId, metadata)
        temp.parentFile?.mkdirs()
        return FileOutputStream(temp)
    }

    override fun completeFile(transferId: String, metadata: FileMetadata): String {
        val temp = tempFile(transferId, metadata)
        if (!temp.isFile) throw IOException("Received data for ${metadata.fileName} is missing")
        root.mkdirs()
        val target = uniqueTarget(safeName(metadata))
        if (!temp.renameTo(target)) {
            // Cross-filesystem fallback: bounded stream copy, then remove temp.
            temp.inputStream().use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) output.write(buffer, 0, read)
                    }
                }
            }
            temp.delete()
        }
        cleanupTransferDir(transferId)
        return target.absolutePath
    }

    override fun discardFile(transferId: String, metadata: FileMetadata) {
        runCatching { tempFile(transferId, metadata).delete() }
        cleanupTransferDir(transferId)
    }

    override fun discardTransfer(transferId: String) {
        runCatching { transferDir(transferId).deleteRecursively() }
    }

    private fun safeName(metadata: FileMetadata): String =
        FileMetadataValidator.sanitizeFileName(metadata.fileName)
            ?: throw IOException("Unusable file name: ${metadata.fileName}")

    private fun transferDir(transferId: String): File {
        // Transfer IDs are peer-influenced; never let one escape the root.
        val safeId = transferId.filter { it.isLetterOrDigit() || it == '-' }
            .ifBlank { "unknown" }
        return File(File(root, TEMP_DIR_NAME), safeId)
    }

    private fun tempFile(transferId: String, metadata: FileMetadata): File {
        val safeFileId = metadata.fileId.filter { it.isLetterOrDigit() || it == '-' }
            .ifBlank { "unknown" }
        return File(transferDir(transferId), "$safeFileId.part")
    }

    private fun cleanupTransferDir(transferId: String) {
        val dir = transferDir(transferId)
        if (dir.isDirectory && dir.list()?.isEmpty() == true) dir.delete()
    }

    /** `name.ext`, then `name (1).ext`, `name (2).ext`, ... — never overwrite. */
    private fun uniqueTarget(fileName: String): File {
        val direct = File(root, fileName)
        if (!direct.exists()) return direct
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val extension = if (dot > 0) fileName.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = File(root, "$base ($counter)$extension")
            if (!candidate.exists()) return candidate
            counter++
        }
    }

    companion object {
        const val TEMP_DIR_NAME = ".incoming"
        private const val COPY_BUFFER_SIZE = 64 * 1024
    }
}
