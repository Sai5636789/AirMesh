package com.airmesh.core.common

import com.airmesh.core.model.FileMetadata

/**
 * Validation for peer-provided (untrusted) file metadata and names.
 * Nothing here allocates storage; callers validate before processing data.
 */
object FileMetadataValidator {

    const val MAX_FILE_SIZE_BYTES: Long = 16L * 1024 * 1024 * 1024 // 16 GiB
    const val MAX_FILE_NAME_LENGTH: Int = 255
    const val MIN_CHUNK_SIZE: Int = 4 * 1024
    const val MAX_CHUNK_SIZE: Int = 4 * 1024 * 1024

    private val sha256Pattern = Regex("^[0-9a-fA-F]{64}$")

    sealed interface Result {
        data object Valid : Result
        data class Invalid(val reason: String) : Result
    }

    fun validate(metadata: FileMetadata): Result {
        if (metadata.fileId.isBlank()) return Result.Invalid("Missing file id")
        if (metadata.fileName.isBlank()) return Result.Invalid("Missing file name")
        if (metadata.fileSize < 0) return Result.Invalid("Negative file size")
        if (metadata.fileSize > MAX_FILE_SIZE_BYTES) {
            return Result.Invalid("File size exceeds the supported maximum")
        }
        if (metadata.chunkSize !in MIN_CHUNK_SIZE..MAX_CHUNK_SIZE) {
            return Result.Invalid("Chunk size out of supported range")
        }
        metadata.sha256?.let {
            if (!sha256Pattern.matches(it)) return Result.Invalid("Malformed SHA-256 digest")
        }
        return Result.Valid
    }

    /**
     * Reduces an untrusted peer-provided name to a safe base name: strips any
     * directory components (path traversal), control characters, and leading
     * dots, and bounds the length. Returns null if nothing usable remains.
     */
    fun sanitizeFileName(rawName: String): String? {
        val base = rawName
            .replace('\\', '/')
            .substringAfterLast('/')
            .filter { it.code >= 0x20 && it.code != 0x7F }
            .trim()
            .trimStart('.')
            .trim()
        if (base.isEmpty()) return null
        return base.take(MAX_FILE_NAME_LENGTH)
    }
}
