package com.airmesh.core.common

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

object Formatters {
    fun bytes(value: Long): String {
        if (value < 0) return "Unknown size"
        if (value < 1024) return "$value B"
        val units = arrayOf("KiB", "MiB", "GiB", "TiB")
        val exp = (ln(value.toDouble()) / ln(1024.0)).toInt().coerceIn(1, units.size)
        val scaled = value / 1024.0.pow(exp.toDouble())
        return String.format(Locale.US, "%.1f %s", scaled, units[exp - 1])
    }

    fun speed(bytesPerSecond: Double): String =
        if (bytesPerSecond <= 0) "—" else "${bytes(bytesPerSecond.toLong())}/s"

    fun eta(seconds: Long?): String = when {
        seconds == null -> "Calculating…"
        seconds < 60 -> "${seconds}s left"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s left"
        else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m left"
    }

    fun dateTime(epochMillis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))

    fun duration(millis: Long?): String = when {
        millis == null -> "—"
        millis < 1000 -> "${millis}ms"
        millis < 60_000 -> String.format(Locale.US, "%.1fs", millis / 1000.0)
        else -> "${millis / 60_000}m ${(millis % 60_000) / 1000}s"
    }
}
