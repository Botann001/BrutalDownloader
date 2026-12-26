package com.example.downloader

import java.util.Locale

data class TrimRange(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

data class TimelineClip(
    val startMs: Long,
    val endMs: Long,
    val deleted: Boolean = false
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

object VideoTrimHelper {
    const val MIN_CLIP_DURATION_MS = 300L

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

class VideoTimelineEditor(initialDurationMs: Long) {
    var durationMs: Long = initialDurationMs.coerceAtLeast(1000L)
        private set

    private var clipList: MutableList<TimelineClip> = mutableListOf(
        TimelineClip(0L, durationMs, deleted = false)
    )
    var selectedClipIndex: Int = 0
        private set

    private val undoStack = ArrayDeque<Pair<List<TimelineClip>, Int>>()

    fun resetDuration(newDurationMs: Long) {
        val safe = newDurationMs.coerceAtLeast(1000L)
        if (safe == durationMs) return
        durationMs = safe
        undoStack.clear()
        clipList = mutableListOf(TimelineClip(0L, durationMs, deleted = false))
        selectedClipIndex = 0
    }

    fun clips(): List<TimelineClip> = clipList.toList()

    fun selectedClip(): TimelineClip? = clipList.getOrNull(selectedClipIndex)

    fun canUndo(): Boolean = undoStack.isNotEmpty()

    fun keptDurationMs(): Long = clipList.filter { !it.deleted }.sumOf { it.durationMs }

    fun keptClipCount(): Int = clipList.count { !it.deleted }

    fun canSplitAt(playheadMs: Long): Boolean {
        val idx = clipIndexAt(playheadMs) ?: return false
        val clip = clipList[idx]
        return (playheadMs - clip.startMs) >= VideoTrimHelper.MIN_CLIP_DURATION_MS &&
            (clip.endMs - playheadMs) >= VideoTrimHelper.MIN_CLIP_DURATION_MS
    }

    fun splitAt(playheadMs: Long): Boolean {
        val idx = clipIndexAt(playheadMs) ?: return false
        val clip = clipList[idx]
        if ((playheadMs - clip.startMs) < VideoTrimHelper.MIN_CLIP_DURATION_MS ||
            (clip.endMs - playheadMs) < VideoTrimHelper.MIN_CLIP_DURATION_MS
        ) {
            return false
        }
        undoStack.addLast(clipList.toList() to selectedClipIndex)
        val first = TimelineClip(clip.startMs, playheadMs, clip.deleted)
        val second = TimelineClip(playheadMs, clip.endMs, clip.deleted)
        clipList[idx] = first
        clipList.add(idx + 1, second)
        selectedClipIndex = idx + 1
        return true
    }

    fun selectClip(index: Int) {
        if (index in clipList.indices) {
            selectedClipIndex = index
        }
    }

    fun selectClipAt(playheadMs: Long): Int {
        val idx = clipIndexAt(playheadMs) ?: 0
        selectedClipIndex = idx
        return idx
    }

    fun canToggleDeleteSelected(): Boolean {
        val clip = selectedClip() ?: return false
        return clip.deleted || keptClipCount() > 1
    }

    fun toggleDeleteSelected(): Boolean {
        val clip = selectedClip() ?: return false
        if (!clip.deleted && keptClipCount() <= 1) {
            return false
        }
        undoStack.addLast(clipList.toList() to selectedClipIndex)
        clipList[selectedClipIndex] = clip.copy(deleted = !clip.deleted)
        return true
    }

    fun undo(): Boolean {
        val prev = undoStack.removeLastOrNull() ?: return false
        clipList = prev.first.toMutableList()
        selectedClipIndex = prev.second.coerceIn(0, clipList.lastIndex)
        return true
    }

    fun exportSegments(): List<TrimRange> {
        val merged = mutableListOf<TrimRange>()
        for (clip in clipList) {
            if (clip.deleted || clip.durationMs <= 0L) continue
            val last = merged.lastOrNull()
            if (last != null && last.endMs == clip.startMs) {
                merged[merged.lastIndex] = TrimRange(last.startMs, clip.endMs)
            } else {
                merged.add(TrimRange(clip.startMs, clip.endMs))
            }
        }
        return merged
    }

    fun isFullOriginal(): Boolean {
        val segments = exportSegments()
        return segments.size == 1 && VideoTrimHelper.isFullClip(durationMs, segments[0])
    }

    fun nextKeptPlaybackPosition(currentMs: Long): Long? {
        val kept = clipList.filter { !it.deleted }
        if (kept.isEmpty()) return null
        val currentIdx = clipIndexAt(currentMs)
        if (currentIdx != null && !clipList[currentIdx].deleted && currentMs < clipList[currentIdx].endMs - 40L) {
            return null
        }
        val next = kept.firstOrNull { it.startMs > currentMs }
        return next?.startMs ?: kept.first().startMs
    }

    fun firstKeptStartMs(): Long = clipList.firstOrNull { !it.deleted }?.startMs ?: 0L

    private fun clipIndexAt(playheadMs: Long): Int? {
        if (clipList.isEmpty()) return null
        val clamped = playheadMs.coerceIn(0L, durationMs)
        val idx = clipList.indexOfFirst { clamped >= it.startMs && clamped < it.endMs }
        return if (idx >= 0) idx else clipList.lastIndex
    }
}
