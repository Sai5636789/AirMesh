package com.airmesh.core.transfer

import com.airmesh.core.model.TransferProgress
import kotlin.math.max

/**
 * Real progress from actual bytes moved: smoothed throughput and ETA from a
 * monotonic clock (never wall time, so clock changes cannot corrupt the
 * numbers). ETA stays null until enough data exists to estimate honestly.
 *
 * The clock is injectable for deterministic tests.
 */
class ProgressTracker(
    private val totalBytes: Long,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var startedAtNanos: Long = -1L
    private var lastSampleAtNanos: Long = -1L
    private var lastSampleBytes: Long = 0L
    private var smoothedBytesPerSecond: Double = 0.0
    private var bytesTransferred: Long = 0L

    val transferred: Long get() = bytesTransferred

    /** Records [bytes] as the new cumulative total and returns a snapshot. */
    fun record(bytes: Long): TransferProgress {
        val now = nanoTime()
        if (startedAtNanos < 0L) {
            startedAtNanos = now
            lastSampleAtNanos = now
            lastSampleBytes = bytes
        }
        bytesTransferred = bytes.coerceIn(0L, max(totalBytes, bytes))

        val sampleElapsedNanos = now - lastSampleAtNanos
        if (sampleElapsedNanos >= MIN_SAMPLE_NANOS && bytes > lastSampleBytes) {
            val instant = (bytes - lastSampleBytes).toDouble() /
                (sampleElapsedNanos.toDouble() / NANOS_PER_SECOND)
            smoothedBytesPerSecond = if (smoothedBytesPerSecond <= 0.0) {
                instant
            } else {
                // Exponential smoothing: responsive, but one slow chunk does
                // not make the displayed speed collapse.
                SMOOTHING_ALPHA * instant + (1.0 - SMOOTHING_ALPHA) * smoothedBytesPerSecond
            }
            lastSampleAtNanos = now
            lastSampleBytes = bytes
        }
        return snapshot(now)
    }

    fun snapshot(): TransferProgress = snapshot(nanoTime())

    private fun snapshot(now: Long): TransferProgress {
        val elapsedNanos = if (startedAtNanos < 0L) 0L else now - startedAtNanos
        // Fall back to the overall average before the first smoothed sample.
        val rate = when {
            smoothedBytesPerSecond > 0.0 -> smoothedBytesPerSecond
            elapsedNanos >= MIN_SAMPLE_NANOS && bytesTransferred > 0L ->
                bytesTransferred.toDouble() / (elapsedNanos.toDouble() / NANOS_PER_SECOND)
            else -> 0.0
        }
        val remaining = (totalBytes - bytesTransferred).coerceAtLeast(0L)
        val eta = when {
            remaining == 0L && totalBytes > 0L -> 0L
            rate > 0.0 && elapsedNanos >= MIN_ETA_NANOS ->
                (remaining.toDouble() / rate).toLong()
            else -> null
        }
        return TransferProgress(
            bytesTransferred = bytesTransferred,
            totalBytes = totalBytes,
            bytesPerSecond = rate,
            etaSeconds = eta,
        )
    }

    companion object {
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val MIN_SAMPLE_NANOS = 100_000_000L // 100 ms
        private const val MIN_ETA_NANOS = 500_000_000L // 500 ms
        private const val SMOOTHING_ALPHA = 0.3
    }
}

/**
 * Decides when a progress update is worth surfacing (UI recomposition and
 * Room writes are both throttled): at most one update per interval, plus a
 * forced update when the caller marks a state change or completion.
 */
class ProgressThrottler(
    private val minIntervalMillis: Long = 250L,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var lastEmittedAtNanos: Long = -1L
    private var lastEmittedBytes: Long = -1L

    fun shouldEmit(bytesTransferred: Long, force: Boolean = false): Boolean {
        val now = nanoTime()
        val due = force ||
            lastEmittedAtNanos < 0L ||
            now - lastEmittedAtNanos >= minIntervalMillis * 1_000_000L
        if (due && (force || bytesTransferred != lastEmittedBytes)) {
            lastEmittedAtNanos = now
            lastEmittedBytes = bytesTransferred
            return true
        }
        return false
    }
}
