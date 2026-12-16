package com.airmesh.core.transfer

import com.airmesh.core.common.DispatcherProvider
import com.airmesh.core.model.FileMetadata
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OutgoingPreparerTest {

    private val dispatchers = DispatcherProvider(
        io = Dispatchers.IO, default = Dispatchers.Default, main = Dispatchers.IO,
    )

    private fun stagingDir(): File =
        Files.createTempDirectory("airmesh-preparer-test").toFile()

    private fun selected(name: String, size: Long): FileMetadata = FileMetadata(
        fileId = UUID.randomUUID().toString(),
        fileName = name,
        mimeType = "application/octet-stream",
        fileSize = size,
        sourceUri = "content://test/$name",
    )

    @Test
    fun `known size file is hashed by streaming`() = runBlocking {
        val data = ByteArray(150_000) { (it % 253).toByte() }
        val preparer = StreamOutgoingPreparer(stagingDir(), dispatchers = dispatchers) {
            ByteArrayInputStream(data)
        }
        val prepared = preparer.prepare(listOf(selected("data.bin", data.size.toLong())))
        assertEquals(data.size.toLong(), prepared[0].metadata.fileSize)
        assertEquals(Sha256.ofBytes(data), prepared[0].metadata.sha256)
        assertEquals(
            data.size,
            prepared[0].openStream().use { it.readBytes().size },
        )
    }

    @Test
    fun `unknown size file is staged while hashing`() = runBlocking {
        val data = "staged content".toByteArray()
        val preparer = StreamOutgoingPreparer(stagingDir(), dispatchers = dispatchers) {
            ByteArrayInputStream(data)
        }
        val prepared = preparer.prepare(listOf(selected("mystery.bin", -1)))
        assertEquals(data.size.toLong(), prepared[0].metadata.fileSize)
        assertEquals(Sha256.ofBytes(data), prepared[0].metadata.sha256)
        assertTrue(prepared[0].openStream().use { it.readBytes() }.contentEquals(data))
        preparer.cleanup(prepared)
    }

    @Test
    fun `file above the configured maximum is rejected before offering`() = runBlocking {
        val preparer = StreamOutgoingPreparer(
            stagingDir(),
            config = TransferConfig(maxFileSizeBytes = 1_000),
            dispatchers = dispatchers,
        ) { ByteArrayInputStream(ByteArray(2_000)) }
        assertThrows(TransferPreparationException::class.java) {
            runBlocking { preparer.prepare(listOf(selected("big.bin", 2_000))) }
        }
        // Unknown size is enforced during staging too.
        assertThrows(TransferPreparationException::class.java) {
            runBlocking { preparer.prepare(listOf(selected("big2.bin", -1))) }
        }
        Unit
    }

    @Test
    fun `file that changed size since selection is rejected`() = runBlocking {
        val preparer = StreamOutgoingPreparer(stagingDir(), dispatchers = dispatchers) {
            ByteArrayInputStream(ByteArray(10))
        }
        assertThrows(TransferPreparationException::class.java) {
            runBlocking { preparer.prepare(listOf(selected("changed.bin", 999))) }
        }
        Unit
    }
}
