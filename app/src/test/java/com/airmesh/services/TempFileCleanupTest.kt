package com.airmesh.services

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TempFileCleanupTest {

    @Test
    fun `deletes only abandoned staging files`() {
        val root = Files.createTempDirectory("airmesh-cleanup").toFile()
        val now = System.currentTimeMillis()
        val old = File(root, "transfer-old/partial.bin").apply {
            parentFile!!.mkdirs(); writeBytes(ByteArray(10))
            setLastModified(now - 48L * 60 * 60 * 1000)
        }
        val fresh = File(root, "transfer-live/partial.bin").apply {
            parentFile!!.mkdirs(); writeBytes(ByteArray(10))
            setLastModified(now - 60_000)
        }
        val deleted = TempFileCleanup.deleteAbandoned(root, now, 24L * 60 * 60 * 1000)
        assertEquals(1, deleted)
        assertFalse(old.exists())
        assertTrue(fresh.exists())
        // Empty abandoned directory pruned, live one kept.
        assertFalse(File(root, "transfer-old").exists())
        assertTrue(File(root, "transfer-live").exists())
    }

    @Test
    fun `missing root is a no-op`() {
        val missing = File(Files.createTempDirectory("airmesh-cleanup").toFile(), "nope")
        assertEquals(0, TempFileCleanup.deleteAbandoned(missing, 0L, 0L))
    }
}
