package com.airmesh.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressTrackerTest {

    private var nowNanos = 0L
    private fun advanceMillis(millis: Long) {
        nowNanos += millis * 1_000_000L
    }

    @Test
    fun `eta is unknown until enough data exists`() {
        val tracker = ProgressTracker(totalBytes = 10_000_000) { nowNanos }
        val first = tracker.record(0)
        assertNull(first.etaSeconds)
        advanceMillis(100)
        val early = tracker.record(100_000)
        assertNull("ETA must not be invented from 100 ms of data", early.etaSeconds)
    }

    @Test
    fun `throughput and eta come from actual bytes and monotonic time`() {
        val tracker = ProgressTracker(totalBytes = 10_000_000) { nowNanos }
        tracker.record(0)
        advanceMillis(1_000)
        val snapshot = tracker.record(1_000_000) // 1 MB in 1 s
        assertEquals(1_000_000.0, snapshot.bytesPerSecond, 1.0)
        assertEquals(9L, snapshot.etaSeconds)
        assertEquals(10, snapshot.percent)
    }

    @Test
    fun `completion reports full progress and zero eta`() {
        val tracker = ProgressTracker(totalBytes = 500) { nowNanos }
        tracker.record(0)
        advanceMillis(2_000)
        val done = tracker.record(500)
        assertEquals(100, done.percent)
        assertEquals(0L, done.etaSeconds)
    }

    @Test
    fun `throttler limits emission rate but always allows forced updates`() {
        val throttler = ProgressThrottler(minIntervalMillis = 250) { nowNanos }
        assertTrue(throttler.shouldEmit(0))
        advanceMillis(100)
        assertTrue(!throttler.shouldEmit(100))
        advanceMillis(200)
        assertTrue(throttler.shouldEmit(200))
        advanceMillis(10)
        assertTrue(throttler.shouldEmit(300, force = true))
    }
}
