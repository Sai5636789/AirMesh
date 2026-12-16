package com.airmesh.core.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.common.FileMetadataValidator
import com.airmesh.core.model.FileMetadata
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.withContext

/** Tunables for one transfer session. Chunk size is bounded by the protocol. */
data class TransferConfig(
    val chunkSize: Int = FileMetadata.DEFAULT_CHUNK_SIZE,
    val maxFileSizeBytes: Long = FileMetadataValidator.MAX_FILE_SIZE_BYTES,
    val offerTimeoutMillis: Long = 120_000,
    val idleTimeoutMillis: Long = 60_000,
) {
    init {
        require(chunkSize in 4 * 1024..256 * 1024) { "Chunk size out of supported range" }
        require(maxFileSizeBytes > 0) { "Maximum file size must be positive" }
        require(offerTimeoutMillis > 0) { "Offer timeout must be positive" }
        require(idleTimeoutMillis > 0) { "Idle timeout must be positive" }
    }
}

class TransferPreparationException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** A file ready to offer: validated metadata with real size and SHA-256. */
class PreparedOutgoingFile(
    val metadata: FileMetadata,
    val openStream: () -> InputStream,
    internal val stagedFile: File? = null,
)

/**
 * Turns user-selected files into offer-ready metadata. Sizes and SHA-256
 * digests are computed by streaming (bounded memory). Providers that report
 * no reliable size are staged into app-controlled storage while hashing, so
 * the offer always carries an exact size; files above the configured
 * maximum are rejected before anything is offered.
 */
interface OutgoingPreparer {
    suspend fun prepare(files: List<FileMetadata>): List<PreparedOutgoingFile>
    fun cleanup(prepared: List<PreparedOutgoingFile>)
}

/**
 * Stream-based preparation. [openSource] supplies the bytes for a selected
 * file (ContentResolver on Android, plain files in tests); returning null
 * means the source can no longer be opened.
 */
class StreamOutgoingPreparer(
    private val stagingDir: File,
    private val config: TransferConfig = TransferConfig(),
    private val dispatchers: DispatcherProvider = DispatcherProvider(),
    private val openSource: (FileMetadata) -> InputStream?,
) : OutgoingPreparer {

    override suspend fun prepare(files: List<FileMetadata>): List<PreparedOutgoingFile> =
        withContext(dispatchers.io) {
            val prepared = mutableListOf<PreparedOutgoingFile>()
            try {
                files.mapTo(prepared) { prepareOne(it) }
                prepared
            } catch (e: Exception) {
                cleanup(prepared)
                throw e
            }
        }

    override fun cleanup(prepared: List<PreparedOutgoingFile>) {
        prepared.forEach { file -> file.stagedFile?.let { runCatching { it.delete() } } }
    }

    private fun prepareOne(file: FileMetadata): PreparedOutgoingFile {
        val safeName = FileMetadataValidator.sanitizeFileName(file.fileName)
            ?: throw TransferPreparationException("“${file.fileName}” has an unusable name.")
        if (file.fileSize > config.maxFileSizeBytes) {
            throw TransferPreparationException(
                "“$safeName” is larger than the supported maximum " +
                    "(${config.maxFileSizeBytes} bytes)."
            )
        }
        val source = openSource(file)
            ?: throw TransferPreparationException("“$safeName” can no longer be opened.")
        return try {
            if (file.fileSize >= 0) {
                val (count, sha256) = source.use { hashAndCount(it, config.maxFileSizeBytes, safeName) }
                if (count != file.fileSize) {
                    throw TransferPreparationException(
                        "“$safeName” changed while it was being prepared. Select it again."
                    )
                }
                PreparedOutgoingFile(
                    metadata = file.copy(
                        fileName = safeName,
                        sha256 = sha256,
                        chunkSize = config.chunkSize,
                    ),
                    openStream = {
                        openSource(file)
                            ?: throw IOException("“$safeName” can no longer be opened.")
                    },
                )
            } else {
                stagingDir.mkdirs()
                val staged = File(stagingDir, "${file.fileId}.stage")
                val (count, sha256) = try {
                    source.use { input ->
                        FileOutputStream(staged).use { output ->
                            hashCountAndCopy(input, output, config.maxFileSizeBytes, safeName)
                        }
                    }
                } catch (e: Exception) {
                    runCatching { staged.delete() }
                    throw e
                }
                PreparedOutgoingFile(
                    metadata = file.copy(
                        fileName = safeName,
                        fileSize = count,
                        sha256 = sha256,
                        chunkSize = config.chunkSize,
                    ),
                    openStream = { FileInputStream(staged) },
                    stagedFile = staged,
                )
            }
        } catch (e: TransferPreparationException) {
            throw e
        } catch (e: IOException) {
            throw TransferPreparationException("Could not read “$safeName”: ${e.message}", e)
        }
    }

    private fun hashAndCount(
        input: InputStream,
        maxBytes: Long,
        displayName: String,
    ): Pair<Long, String> {
        val digest = Sha256.newDigest()
        val buffer = ByteArray(BUFFER_SIZE)
        var count = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            count += read
            if (count > maxBytes) {
                throw TransferPreparationException(
                    "“$displayName” is larger than the supported maximum ($maxBytes bytes)."
                )
            }
            digest.update(buffer, 0, read)
        }
        return count to Sha256.hex(digest.digest())
    }

    private fun hashCountAndCopy(
        input: InputStream,
        output: FileOutputStream,
        maxBytes: Long,
        displayName: String,
    ): Pair<Long, String> {
        val digest = Sha256.newDigest()
        val buffer = ByteArray(BUFFER_SIZE)
        var count = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            count += read
            if (count > maxBytes) {
                throw TransferPreparationException(
                    "“$displayName” is larger than the supported maximum ($maxBytes bytes)."
                )
            }
            digest.update(buffer, 0, read)
            output.write(buffer, 0, read)
        }
        output.flush()
        return count to Sha256.hex(digest.digest())
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
