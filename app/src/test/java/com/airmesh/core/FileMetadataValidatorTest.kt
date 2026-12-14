package com.airmesh.core

import com.airmesh.core.common.FileMetadataValidator
import com.airmesh.core.model.FileMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FileMetadataValidatorTest {

    private fun metadata(
        fileName: String = "report.pdf",
        fileSize: Long = 1024,
        sha256: String? = null,
        chunkSize: Int = 64 * 1024,
    ) = FileMetadata(
        fileId = "file-1",
        fileName = fileName,
        mimeType = "application/pdf",
        fileSize = fileSize,
        sha256 = sha256,
        chunkSize = chunkSize,
    )

    @Test
    fun `valid metadata passes`() {
        assertEquals(
            FileMetadataValidator.Result.Valid,
            FileMetadataValidator.validate(metadata(sha256 = "a".repeat(64))),
        )
    }

    @Test
    fun `negative and oversized files are rejected`() {
        assertTrue(
            FileMetadataValidator.validate(metadata(fileSize = -1))
                is FileMetadataValidator.Result.Invalid
        )
        assertTrue(
            FileMetadataValidator.validate(
                metadata(fileSize = FileMetadataValidator.MAX_FILE_SIZE_BYTES + 1)
            ) is FileMetadataValidator.Result.Invalid
        )
    }

    @Test
    fun `malformed digest and chunk size are rejected`() {
        assertTrue(
            FileMetadataValidator.validate(metadata(sha256 = "not-a-hash"))
                is FileMetadataValidator.Result.Invalid
        )
        assertTrue(
            FileMetadataValidator.validate(metadata(chunkSize = 128))
                is FileMetadataValidator.Result.Invalid
        )
    }

    @Test
    fun `sanitize strips path traversal`() {
        assertEquals("passwd", FileMetadataValidator.sanitizeFileName("../../etc/passwd"))
        assertEquals("report.pdf", FileMetadataValidator.sanitizeFileName("C:\\Users\\x\\report.pdf"))
        assertEquals("hidden.txt", FileMetadataValidator.sanitizeFileName("...hidden.txt"))
    }

    @Test
    fun `sanitize rejects empty results`() {
        assertNull(FileMetadataValidator.sanitizeFileName(""))
        assertNull(FileMetadataValidator.sanitizeFileName("../.."))
        assertNull(FileMetadataValidator.sanitizeFileName("   "))
    }
}
