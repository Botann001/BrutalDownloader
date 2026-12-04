package com.example.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadUrlHistoryTest {
    @Test
    fun normalizesTrackingParamsTrailingSlashesAndYoutubeShareLinks() {
        val shareUrl = "https://youtu.be/dQw4w9WgXcQ?si=abc123"
        val webUrl = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&feature=shared"
        assertEquals(
            DownloadUrlHistory.normalizeUrl(webUrl),
            DownloadUrlHistory.normalizeUrl(shareUrl)
        )

        val igOne = "https://www.instagram.com/reel/ABC123/?igsh=tracking99"
        val igTwo = "https://instagram.com/reel/ABC123#share"
        assertEquals(
            DownloadUrlHistory.normalizeUrl(igTwo),
            DownloadUrlHistory.normalizeUrl(igOne)
        )

        val twitterOne = "https://twitter.com/user/status/12345?s=20&t=xyz"
        val xTwo = "https://x.com/user/status/12345/"
        assertEquals(
            DownloadUrlHistory.normalizeUrl(xTwo),
            DownloadUrlHistory.normalizeUrl(twitterOne)
        )
    }

    @Test
    fun distinguishesDifferentVideosAndDetectsDuplicatesInHistory() {
        var history = emptyList<String>()
        history = DownloadUrlHistory.addToHistory(history, "https://youtu.be/videoOne111?si=foo")

        assertTrue(DownloadUrlHistory.containsUrl(history, "https://www.youtube.com/watch?v=videoOne111"))
        assertFalse(DownloadUrlHistory.containsUrl(history, "https://www.youtube.com/watch?v=videoTwo222"))
    }
}
