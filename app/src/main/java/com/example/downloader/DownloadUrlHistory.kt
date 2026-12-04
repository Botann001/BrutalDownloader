package com.example.downloader

import android.content.SharedPreferences
import org.json.JSONArray
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

object DownloadUrlHistory {
    const val PREF_DOWNLOADED_URLS = "downloaded_urls"
    private const val MAX_HISTORY = 200

    private val TRACKING_QUERY_PARAMS = setOf(
        "si",
        "igsh",
        "igshid",
        "fbclid",
        "gclid",
        "feature",
        "pp",
        "s",
        "t",
        "ref",
        "ref_src",
        "ref_url",
        "mibextid"
    )

    fun normalizeUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = URI(trimmed)
            val scheme = (uri.scheme ?: "").lowercase()
            var host = (uri.host ?: "").lowercase()
            if (host.startsWith("www.")) host = host.removePrefix("www.")
            if (host == "m.youtube.com" || host == "music.youtube.com") host = "youtube.com"
            if (host == "twitter.com" || host == "mobile.twitter.com" || host == "m.twitter.com") host = "x.com"
            if (host == "m.facebook.com") host = "facebook.com"

            if (scheme.isEmpty() || host.isEmpty()) {
                return trimmed.trimEnd('/')
            }

            val portSuffix = if (uri.port != -1 &&
                !((scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443))
            ) ":${uri.port}" else ""

            var path = (uri.rawPath ?: "").replace(Regex("/{2,}"), "/")
            if (path.length > 1) path = path.trimEnd('/')

            val queryPairs = parseQueryPairs(uri.rawQuery)
                .filter { (key, _) ->
                    val lower = key.lowercase()
                    !lower.startsWith("utm_") && lower !in TRACKING_QUERY_PARAMS
                }

            // Canonicalize share links like youtu.be/<id> -> youtube.com/watch?v=<id>
            if (host == "youtu.be" && path.length > 1) {
                val videoId = path.trimStart('/').substringBefore('/')
                if (videoId.isNotEmpty()) {
                    host = "youtube.com"
                    path = "/watch"
                    val filtered = queryPairs.filterNot { it.first == "v" } + ("v" to videoId)
                    return buildNormalized(scheme, host, portSuffix, path, filtered)
                }
            }

            buildNormalized(scheme, host, portSuffix, path, queryPairs)
        } catch (_: Exception) {
            trimmed.substringBefore('#').trimEnd('/')
        }
    }

    private fun buildNormalized(
        scheme: String,
        host: String,
        portSuffix: String,
        path: String,
        queryPairs: List<Pair<String, String>>
    ): String {
        val sortedQuery = queryPairs
            .sortedWith(compareBy({ it.first }, { it.second }))
            .joinToString("&") { (k, v) ->
                val ek = URLEncoder.encode(k, "UTF-8")
                if (v.isEmpty()) ek else "$ek=${URLEncoder.encode(v, "UTF-8")}"
            }
        return buildString {
            append(scheme).append("://").append(host).append(portSuffix).append(path)
            if (sortedQuery.isNotEmpty()) append('?').append(sortedQuery)
        }
    }

    private fun parseQueryPairs(rawQuery: String?): List<Pair<String, String>> {
        if (rawQuery.isNullOrBlank()) return emptyList()
        return rawQuery.split('&')
            .filter { it.isNotEmpty() }
            .map { part ->
                val idx = part.indexOf('=')
                if (idx >= 0) {
                    decode(part.substring(0, idx)) to decode(part.substring(idx + 1))
                } else {
                    decode(part) to ""
                }
            }
    }

    private fun decode(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }

    fun decodeHistory(serialized: String?): List<String> {
        if (serialized.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONArray(serialized)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val value = array.optString(i, "").trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeHistory(items: List<String>): String {
        val array = JSONArray()
        items.takeLast(MAX_HISTORY).forEach { array.put(it) }
        return array.toString()
    }

    fun addToHistory(existing: List<String>, rawUrl: String): List<String> {
        val normalized = normalizeUrl(rawUrl)
        if (normalized.isEmpty()) return existing
        val deduplicated = existing.filterNot { it == normalized } + normalized
        return deduplicated.takeLast(MAX_HISTORY)
    }

    fun containsUrl(existing: List<String>, rawUrl: String): Boolean {
        val normalized = normalizeUrl(rawUrl)
        return normalized.isNotEmpty() && existing.contains(normalized)
    }

    fun isDownloaded(prefs: SharedPreferences, rawUrl: String): Boolean {
        val history = decodeHistory(prefs.getString(PREF_DOWNLOADED_URLS, null))
        return containsUrl(history, rawUrl)
    }

    fun recordDownloaded(prefs: SharedPreferences, rawUrl: String) {
        val existing = decodeHistory(prefs.getString(PREF_DOWNLOADED_URLS, null))
        val updated = addToHistory(existing, rawUrl)
        prefs.edit().putString(PREF_DOWNLOADED_URLS, encodeHistory(updated)).apply()
    }
}
