package com.example.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTrimHelperTest {
    @Test
    fun clampsRangeAndEnforcesMinimumClipDuration() {
        val normal = VideoTrimHelper.normalizeRange(10_000L, 1_500L, 6_250L)
        assertEquals(TrimRange(1_500L, 6_250L), normal)

        val inverted = VideoTrimHelper.normalizeRange(10_000L, 8_000L, 8_100L)
        assertEquals(500L, inverted.durationMs)
        assertEquals(8_000L, inverted.startMs)
        assertEquals(8_500L, inverted.endMs)

        val nearEnd = VideoTrimHelper.normalizeRange(10_000L, 9_900L, 12_000L)
        assertEquals(9_500L, nearEnd.startMs)
        assertEquals(10_000L, nearEnd.endMs)

        val shortVideo = VideoTrimHelper.normalizeRange(300L, 0L, 300L)
        assertEquals(TrimRange(0L, 300L), shortVideo)
    }

    @Test
    fun detectsFullClipAndFormatsTimestampsCleanly() {
        assertTrue(VideoTrimHelper.isFullClip(10_000L, TrimRange(0L, 10_000L)))
        assertFalse(VideoTrimHelper.isFullClip(10_000L, TrimRange(1_000L, 10_000L)))

        assertEquals("00:05.3", VideoTrimHelper.formatTimestamp(5_320L))
        assertEquals("01:05.0", VideoTrimHelper.formatTimestamp(65_000L))
        assertEquals("1:01:05", VideoTrimHelper.formatTimestamp(3_665_400L, includeTenths = false))
    }
}
