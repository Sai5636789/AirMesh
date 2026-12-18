package com.airmesh.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferBenchmarkTest {

    @Test
    fun `throughput uses decimal megabytes per second`() {
        val result = TransferBenchmark.Result(
            sizeBytes = 50_000_000, chunkBytes = 64 * 1024,
            prepMillis = 10, transferMillis = 500, integrityMillis = 20,
            heapDeltaBytes = 0, verified = true,
        )
        assertEquals(100.0, result.throughputMbPerSec, 0.001)
    }

    @Test
    fun `small benchmark transfer verifies end to end`() {
        val result = TransferBenchmark.runOnce(1_000_000, 16 * 1024, seed = 3)
        assertTrue("benchmark transfer must verify", result.verified)
        assertTrue(result.transferMillis > 0)
        assertTrue(result.throughputMbPerSec > 0.0)
    }
}
