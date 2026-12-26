package com.example.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTrimHelperTest {
    @Test
    fun clampsRangeAndEnforcesMinimumClipDuration() {
        val normal = VideoTrimHelper.normalizeRange(10_000L, 1_500L, 6_250L)
        assertEquals(TrimRange(1_500L, 6_250L), normal)

        val nearEnd = VideoTrimHelper.normalizeRange(10_000L, 9_900L, 12_000L)
        assertEquals(9_700L, nearEnd.startMs)
        assertEquals(10_000L, nearEnd.endMs)
    }

    @Test
    fun timelineSplitsDeletesMiddleSectionsUndoesAndMergesContiguousExports() {
        val editor = VideoTimelineEditor(20_000L)
        assertTrue(editor.isFullOriginal())

        // Split at 5s and 10s, then delete middle [5s..10s].
        assertTrue(editor.splitAt(5_000L))
        assertTrue(editor.splitAt(10_000L))
        assertEquals(3, editor.clips().size)

        editor.selectClip(1) // [5s..10s]
        assertTrue(editor.toggleDeleteSelected())
        assertEquals(15_000L, editor.keptDurationMs())
        assertFalse(editor.isFullOriginal())
        assertEquals(
            listOf(TrimRange(0L, 5_000L), TrimRange(10_000L, 20_000L)),
            editor.exportSegments()
        )

        // Skip-playback jumps straight from deleted segment [5s..10s] to 10s.
        assertNull(editor.nextKeptPlaybackPosition(2_000L))
        assertEquals(10_000L, editor.nextKeptPlaybackPosition(6_000L))

        // Undo restores [5s..10s], merging export back into full [0..20s].
        assertTrue(editor.undo())
        assertEquals(20_000L, editor.keptDurationMs())
        assertTrue(editor.isFullOriginal())
        assertEquals(listOf(TrimRange(0L, 20_000L)), editor.exportSegments())
    }

    @Test
    fun refusesToDeleteLastRemainingKeptClipAndRejectsTinySplits() {
        val editor = VideoTimelineEditor(10_000L)
        assertFalse(editor.splitAt(150L))
        assertFalse(editor.toggleDeleteSelected())
        assertEquals("00:05.3", VideoTrimHelper.formatTimestamp(5_320L))
    }
}
