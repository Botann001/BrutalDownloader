package com.example.downloader

import java.util.Locale

data class TrimRange(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

object VideoTrimHelper {
    const val MIN_CLIP_DURATION_MS = 500L

    fun normalizeRange(durationMs: Long, startMs: Long, endMs: Long): TrimRange {
        require(durationMs > 0L) { "Durasi video tidak valid ($durationMs ms)." }
        val minSpan = minOf(MIN_CLIP_DURATION_MS, durationMs)
        var clampedStart = startMs.coerceIn(0L, durationMs - minSpan)
        var clampedEnd = endMs.coerceIn(minSpan, durationMs)
        if (clampedEnd - clampedStart < minSpan) {
            clampedEnd = (clampedStart + minSpan).coerceAtMost(durationMs)
            clampedStart = (clampedEnd - minSpan).coerceAtLeast(0L)
        }
        return TrimRange(clampedStart, clampedEnd)
    }

    fun isFullClip(durationMs: Long, range: TrimRange): Boolean =
        range.startMs <= 50L && range.endMs >= (durationMs - 50L)

    fun formatTimestamp(ms: Long, includeTenths: Boolean = true): String {
        val safeMs = ms.coerceAtLeast(0L)
        val totalSeconds = safeMs / 1000L
        val tenths = (safeMs % 1000L) / 100L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            if (includeTenths) {
                String.format(Locale.US, "%d:%02d:%02d.%d", hours, minutes, seconds, tenths)
            } else {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            }
        } else {
            if (includeTenths) {
                String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }
}
