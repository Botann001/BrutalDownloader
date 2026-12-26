package com.example.downloader

import java.io.IOException

data class TwitterVideoFormTokens(
    val csrfToken: String,
    val gqlToken: String? = null
)

data class TwitterVideoChoice(
    val url: String,
    val width: Int,
    val height: Int,
    val videoIndex: Int
)

object TwitterVideoDownloaderParser {
    private val INPUT_TAG_REGEX = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ATTR_REGEX = Regex("""([a-zA-Z0-9_-]+)\s*=\s*["']([^"']*)["']""")
    private val CARD_SPLIT_REGEX = Regex("""<div[^>]*class=["'][^"']*card-header[^"']*["']""", RegexOption.IGNORE_CASE)
    private val VIDEO_ANCHOR_REGEX = Regex(
        """<a\b[^>]*href=["'](https://video\.twimg\.com/[^"']+)["'][^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE
    )
    private val DIM_REGEX = Regex("""(\d{2,5})\s*[xX]\s*(\d{2,5})""")

    fun parseFormTokens(html: String): TwitterVideoFormTokens {
        var csrf: String? = null
        var gql: String? = null
        for (match in INPUT_TAG_REGEX.findAll(html)) {
            val attrs = mutableMapOf<String, String>()
            for (attr in ATTR_REGEX.findAll(match.value)) {
                attrs[attr.groupValues[1].lowercase()] = attr.groupValues[2]
            }
            when (attrs["name"]) {
                "csrfmiddlewaretoken" -> csrf = attrs["value"]?.takeIf { it.isNotBlank() }
                "gql" -> gql = attrs["value"]?.takeIf { it.isNotBlank() }
            }
        }
        val token = csrf ?: throw IOException("Token CSRF twittervideodownloader.com tidak ditemukan.")
        return TwitterVideoFormTokens(token, gql)
    }

    fun parseVideos(html: String, requestedResolution: String = "BEST"): List<TwitterVideoChoice> {
        val sections = splitCardSections(html)
        val rawGroups = mutableListOf<List<Variant>>()

        for (section in sections) {
            val sectionVariants = mutableMapOf<String, MutableList<Variant>>()
            for (match in VIDEO_ANCHOR_REGEX.findAll(section)) {
                val url = match.groupValues[1].replace("&amp;", "&").trim()
                if (!url.startsWith("https://")) continue
                val labelText = match.groupValues[0] + " " + match.groupValues[2]
                val dims = DIM_REGEX.find(labelText) ?: DIM_REGEX.find(url)
                val width = dims?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val height = dims?.groupValues?.get(2)?.toIntOrNull() ?: 0
                val groupKey = mediaGroupKey(url)
                val list = sectionVariants.getOrPut(groupKey) { mutableListOf() }
                if (list.none { it.url == url }) {
                    list.add(Variant(url, width, height))
                }
            }
            rawGroups.addAll(sectionVariants.values)
        }

        if (rawGroups.isEmpty()) {
            throw IOException("TwitterVideoDownloader tidak menemukan tautan video.")
        }

        return rawGroups.mapIndexed { idx, variants ->
            val picked = pickVariant(variants, requestedResolution)
            TwitterVideoChoice(picked.url, picked.width, picked.height, idx + 1)
        }
    }

    private fun splitCardSections(html: String): List<String> {
        val matches = CARD_SPLIT_REGEX.findAll(html).toList()
        if (matches.size <= 1) return listOf(html)
        val result = mutableListOf<String>()
        for (i in matches.indices) {
            val start = matches[i].range.first
            val end = if (i + 1 < matches.size) matches[i + 1].range.first else html.length
            result.add(html.substring(start, end))
        }
        return result
    }

    private fun mediaGroupKey(url: String): String {
        val withoutQuery = url.substringBefore('?')
        val mediaIdMatch = Regex("""/(?:amplify_video|ext_tw_video|tweet_video)/(\d+)/""").find(withoutQuery)
        if (mediaIdMatch != null) return mediaIdMatch.groupValues[1]
        return withoutQuery.replace(DIM_REGEX, "")
    }

    private fun pickVariant(variants: List<Variant>, requestedResolution: String): Variant {
        val sortedDesc = variants.sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.width })
        val targetHeight = when {
            requestedResolution.contains("720") -> 720
            requestedResolution.contains("480") -> 480
            requestedResolution.contains("360") -> 360
            else -> null
        }
        if (targetHeight == null) {
            return sortedDesc.first()
        }
        val underOrEqual = sortedDesc.filter { it.height in 1..targetHeight }
        if (underOrEqual.isNotEmpty()) {
            return underOrEqual.first()
        }
        return sortedDesc.last()
    }

    private data class Variant(val url: String, val width: Int, val height: Int)
}
