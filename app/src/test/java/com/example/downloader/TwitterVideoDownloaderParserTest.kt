package com.example.downloader

import org.junit.Assert.assertEquals
import org.junit.Test

class TwitterVideoDownloaderParserTest {
    @Test
    fun extractsCsrfAndOptionalGqlRegardlessOfAttributeOrder() {
        val html = """
            <form id="myForm" action="/download" method="post">
              <input value="csrf-secret-123" name="csrfmiddlewaretoken" type="hidden">
              <input type="hidden" name="gql" value="gAAAAABtestToken==">
            </form>
        """.trimIndent()
        val tokens = TwitterVideoDownloaderParser.parseFormTokens(html)
        assertEquals("csrf-secret-123", tokens.csrfToken)
        assertEquals("gAAAAABtestToken==", tokens.gqlToken)
    }

    @Test
    fun groupsVariantsPerVideoCardAndSelectsRequestedResolution() {
        val html = """
            <div class="card-header">Video 1</div>
            <a href="https://video.twimg.com/amplify_video/111/vid/avc1/360x270/a.mp4?tag=29" data-filename="360x270: mp4">Download 360x270: mp4</a>
            <a href="https://video.twimg.com/amplify_video/111/vid/avc1/480x360/b.mp4?tag=29" data-filename="480x360: mp4">Download 480x360: mp4</a>
            <a href="https://video.twimg.com/amplify_video/111/vid/avc1/960x720/c.mp4?tag=29" data-filename="960x720: mp4">Download 960x720: mp4</a>
            <div class="card-header">Video 2</div>
            <a href="https://video.twimg.com/ext_tw_video/222/vid/avc1/720x1280/d.mp4" data-filename="720x1280: mp4">Download 720x1280: mp4</a>
        """.trimIndent()

        val best = TwitterVideoDownloaderParser.parseVideos(html, "BEST")
        assertEquals(2, best.size)
        assertEquals("https://video.twimg.com/amplify_video/111/vid/avc1/960x720/c.mp4?tag=29", best[0].url)
        assertEquals(720, best[0].height)
        assertEquals("https://video.twimg.com/ext_tw_video/222/vid/avc1/720x1280/d.mp4", best[1].url)

        val res360 = TwitterVideoDownloaderParser.parseVideos(html, "360")
        assertEquals("https://video.twimg.com/amplify_video/111/vid/avc1/480x360/b.mp4?tag=29", res360[0].url)
        assertEquals(360, res360[0].height)
    }
}
