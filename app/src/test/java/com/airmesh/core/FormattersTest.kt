package com.airmesh.core

import com.airmesh.core.common.Formatters
import com.airmesh.core.model.TransferProgress
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattersTest {

    @Test
    fun `bytes formats binary units`() {
        assertEquals("0 B", Formatters.bytes(0))
        assertEquals("512 B", Formatters.bytes(512))
        assertEquals("1.0 KiB", Formatters.bytes(1024))
        assertEquals("1.5 MiB", Formatters.bytes(1536 * 1024))
        assertEquals("Unknown size", Formatters.bytes(-1))
    }

    @Test
    fun `progress fraction and percent are bounded`() {
        assertEquals(50, TransferProgress(50, 100).percent)
        assertEquals(100, TransferProgress(150, 100).percent)
        assertEquals(0, TransferProgress(10, 0).percent)
    }

    @Test
    fun `eta formats unknown and known values`() {
        assertEquals("Calculating…", Formatters.eta(null))
        assertEquals("45s left", Formatters.eta(45))
        assertEquals("2m 5s left", Formatters.eta(125))
    }
}
