package com.airmesh.core.transfer

import com.airmesh.core.model.FileMetadata
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectoryIncomingFileStoreTest {

    private fun metadata(name: String): FileMetadata = FileMetadata(
        fileId = UUID.randomUUID().toString(),
        fileName = name,
        mimeType = "text/plain",
        fileSize = 5,
        sha256 = Sha256.ofBytes("hello".toByteArray()),
    )

    private fun tempRoot(): File = Files.createTempDirectory("airmesh-store-test").toFile()

    @Test
    fun `verified file is published with its real content`() {
        val root = tempRoot()
        val store = DirectoryIncomingFileStore(root)
        val file = metadata("notes.txt")
        val transferId = UUID.randomUUID().toString()
        store.beginFile(transferId, file).use { it.write("hello".toByteArray()) }
        val published = File(store.completeFile(transferId, file))
        assertTrue(published.isFile)
        assertEquals("hello", published.readText())
        assertEquals(root.absolutePath, published.parentFile!!.absolutePath)
    }

    @Test
    fun `publishing never overwrites an existing file`() {
        val root = tempRoot()
        File(root, "notes.txt").writeText("original")
        val store = DirectoryIncomingFileStore(root)
        val file = metadata("notes.txt")
        val transferId = UUID.randomUUID().toString()
        store.beginFile(transferId, file).use { it.write("hello".toByteArray()) }
        val published = File(store.completeFile(transferId, file))
        assertEquals("notes (1).txt", published.name)
        assertEquals("original", File(root, "notes.txt").readText())
        assertEquals("hello", published.readText())
    }

    @Test
    fun `path traversal names are reduced to a safe base name inside the root`() {
        val root = tempRoot()
        val store = DirectoryIncomingFileStore(root)
        val file = metadata("../../evil.txt")
        val transferId = UUID.randomUUID().toString()
        store.beginFile(transferId, file).use { it.write("hello".toByteArray()) }
        val published = File(store.completeFile(transferId, file))
        assertEquals("evil.txt", published.name)
        assertEquals(root.absolutePath, published.parentFile!!.absolutePath)
        assertFalse(File(root.parentFile, "evil.txt").exists())
    }

    @Test
    fun `discard removes temporary data and publishes nothing`() {
        val root = tempRoot()
        val store = DirectoryIncomingFileStore(root)
        val file = metadata("partial.bin")
        val transferId = UUID.randomUUID().toString()
        store.beginFile(transferId, file).use { it.write("hel".toByteArray()) }
        store.discardTransfer(transferId)
        val remaining = root.walkTopDown().filter { it.isFile }.toList()
        assertTrue("expected no files left, found $remaining", remaining.isEmpty())
    }
}
