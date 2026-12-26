package com.example.downloader

import android.Manifest
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.ui.PlayerView
import org.schabi.newpipe.extractor.MediaFormat as NewPipeMediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.OvershootInterpolator
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.coroutines.resume

class MainActivity : AppCompatActivity() {

    private lateinit var urlEditText: EditText
    private lateinit var pasteButton: View
    private lateinit var clearButton: View
    private lateinit var downloadButton: View
    private lateinit var downloadAudioButton: View
    private lateinit var trimModeCheck: CheckBox
    private lateinit var progressBar: ProgressBar
    private lateinit var percentTextView: TextView
    private lateinit var statusTextView: TextView
    private lateinit var previewContainer: LinearLayout
    private lateinit var extractorWebView: WebView
    private lateinit var mainScrollView: ScrollView
    private lateinit var impactBanner: View
    private lateinit var bannerTitleTextView: TextView
    private lateinit var bannerDescTextView: TextView
    private lateinit var playMediaButton: Button
    private lateinit var closeBannerButton: View
    private lateinit var themeToggleButton: TextView
    private lateinit var platformChips: Map<String, TextView>
    private lateinit var qualityChips: Map<String, TextView>
    private var selectedPlatformKey: String = "AUTO-DETECT"
    private var selectedQualityKey: String = "BEST"
    private var lastSavedMedia: SavedMedia? = null
    private val dismissBannerRunnable = Runnable { dismissBanner() }

    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pendingAudioOnly: Boolean? = null
    @Volatile
    private var newPipeInitialized = false

    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        val audioOnly = pendingAudioOnly
        pendingAudioOnly = null
        downloadButton.isEnabled = true
        downloadAudioButton.isEnabled = true
        if (isGranted && audioOnly != null) {
            processDownload(audioOnly)
        } else if (!isGranted) {
            log("> [!] Download dibatalkan: izin penyimpanan diperlukan pada Android 9 ke bawah.")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        val prefs = getSharedPreferences("brutal_prefs", Context.MODE_PRIVATE)
        val isDarkMode = prefs.getBoolean("dark_mode", false)
        AppCompatDelegate.setDefaultNightMode(
            if (isDarkMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        themeToggleButton = findViewById(R.id.themeToggleButton)
        themeToggleButton.text = if (isDarkMode) "☀ TERANG" else "☾ GELAP"
        applySquashAndStretch(themeToggleButton) {
            val nextDark = !prefs.getBoolean("dark_mode", false)
            prefs.edit().putBoolean("dark_mode", nextDark).apply()
            AppCompatDelegate.setDefaultNightMode(
                if (nextDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
            recreate()
        }

        urlEditText = findViewById(R.id.urlEditText)
        pasteButton = findViewById(R.id.pasteButton)
        clearButton = findViewById(R.id.clearButton)
        downloadButton = findViewById(R.id.downloadButton)
        downloadAudioButton = findViewById(R.id.downloadAudioButton)
        trimModeCheck = findViewById(R.id.trimModeCheck)
        progressBar = findViewById(R.id.progressBar)
        percentTextView = findViewById(R.id.percentTextView)
        statusTextView = findViewById(R.id.statusTextView)
        previewContainer = findViewById(R.id.previewContainer)
        extractorWebView = findViewById(R.id.extractorWebView)
        mainScrollView = findViewById(R.id.mainScrollView)
        impactBanner = findViewById(R.id.impactBanner)
        bannerTitleTextView = findViewById(R.id.bannerTitleTextView)
        bannerDescTextView = findViewById(R.id.bannerDescTextView)
        playMediaButton = findViewById(R.id.playMediaButton)
        closeBannerButton = findViewById(R.id.closeBannerButton)

        closeBannerButton.setOnClickListener { dismissBanner() }

        platformChips = linkedMapOf(
            "AUTO-DETECT" to findViewById(R.id.chipPlatformAuto),
            "TIKTOK" to findViewById(R.id.chipPlatformTikTok),
            "INSTAGRAM" to findViewById(R.id.chipPlatformInstagram),
            "YOUTUBE" to findViewById(R.id.chipPlatformYouTube),
            "TWITTER / X" to findViewById(R.id.chipPlatformX),
            "FACEBOOK" to findViewById(R.id.chipPlatformFacebook)
        )
        qualityChips = linkedMapOf(
            "BEST" to findViewById(R.id.chipQualityBest),
            "1080P" to findViewById(R.id.chipQuality1080),
            "720P" to findViewById(R.id.chipQuality720),
            "480P" to findViewById(R.id.chipQuality480)
        )

        platformChips.forEach { (key, view) ->
            view.setOnClickListener {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                selectPlatformChip(key)
            }
        }
        qualityChips.forEach { (key, view) ->
            view.setOnClickListener {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                selectQualityChip(key)
            }
        }
        selectPlatformChip("AUTO-DETECT")
        selectQualityChip("BEST")

        urlEditText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString()?.trim().orEmpty()
                if (downloadButton.isEnabled) {
                    percentTextView.text = if (text.isNotEmpty()) "1/1 FILE" else "0/1 FILE"
                }
            }
        })

        setupWebView()

        applySquashAndStretch(pasteButton) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val rawText = clip.getItemAt(0).text?.toString() ?: ""
                val cleanUrl = extractCleanUrl(rawText)
                if (cleanUrl.isNotEmpty()) {
                    urlEditText.setText(cleanUrl)
                    urlEditText.setSelection(cleanUrl.length)
                    log("> URL ditempel:\n$cleanUrl")
                    autoSelectPlatform(cleanUrl)
                    val prefs = getSharedPreferences("brutal_prefs", Context.MODE_PRIVATE)
                    if (DownloadUrlHistory.isDownloaded(prefs, cleanUrl)) {
                        log("> [!] Info: Link ini sudah pernah diunduh sebelumnya.")
                        Toast.makeText(this, "Link ini sudah pernah diunduh sebelumnya", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this, "Teks bukan tautan URL!", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "Clipboard kosong", Toast.LENGTH_SHORT).show()
            }
        }

        applySquashAndStretch(clearButton) {
            urlEditText.text?.clear()
            previewContainer.visibility = View.GONE
            percentTextView.text = "0/1 FILE"
            log("> Input dibersihkan. Siap menerima link.")
        }

        applySquashAndStretch(downloadButton) {
            processDownload(isAudioOnly = false)
        }

        applySquashAndStretch(downloadAudioButton) {
            processDownload(isAudioOnly = true)
        }

        applySquashAndStretch(playMediaButton) {
            lastSavedMedia?.let { openMedia(it) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        extractorWebView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            databaseEnabled = true
            userAgentString = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36"
        }
    }

    private fun extractCleanUrl(input: String): String {
        val pattern = Pattern.compile("https?://[a-zA-Z0-9._/\\-+?=%&@#]+")
        val matcher = pattern.matcher(input)
        return if (matcher.find()) matcher.group(0) ?: "" else input.trim()
    }

    private fun hasStoragePermission(): Boolean =
        Build.VERSION.SDK_INT > Build.VERSION_CODES.P || ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

    override fun onDestroy() {
        downloadScope.cancel()
        client.dispatcher.cancelAll()
        extractorWebView.destroy()
        super.onDestroy()
    }

    private fun selectPlatformChip(platformKey: String) {
        selectedPlatformKey = platformKey
        platformChips.forEach { (key, view) -> view.isSelected = (key == platformKey) }
    }

    private fun selectQualityChip(qualityKey: String) {
        selectedQualityKey = qualityKey
        qualityChips.forEach { (key, view) -> view.isSelected = (key == qualityKey) }
    }

    private fun autoSelectPlatform(url: String) {
        val lower = url.lowercase()
        when {
            lower.contains("tiktok.com") || lower.contains("douyin.com") -> selectPlatformChip("TIKTOK")
            lower.contains("instagram.com") || lower.contains("instagr.am") -> selectPlatformChip("INSTAGRAM")
            lower.contains("youtube.com") || lower.contains("youtu.be") -> selectPlatformChip("YOUTUBE")
            lower.contains("twitter.com") || lower.contains("x.com") -> selectPlatformChip("TWITTER / X")
            lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") -> selectPlatformChip("FACEBOOK")
            else -> selectPlatformChip("AUTO-DETECT")
        }
    }

    private fun log(message: String) {
        runOnUiThread {
            statusTextView.text = message
        }
    }

    private fun appendLog(line: String) {
        runOnUiThread {
            val current = statusTextView.text.toString()
            statusTextView.text = "$current\n$line"
        }
    }

    private fun processDownload(isAudioOnly: Boolean, forceRedownload: Boolean = false) {
        val rawInput = urlEditText.text.toString().trim()
        val rawUrl = extractCleanUrl(rawInput)

        if (rawUrl.isEmpty()) {
            log("> Link kosong. Tempel link dulu.")
            Toast.makeText(this, "Masukkan URL terlebih dahulu!", Toast.LENGTH_SHORT).show()
            return
        }

        if (!hasStoragePermission()) {
            if (pendingAudioOnly == null) {
                pendingAudioOnly = isAudioOnly
                downloadButton.isEnabled = false
                downloadAudioButton.isEnabled = false
                requestPermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            return
        }

        val prefs = getSharedPreferences("brutal_prefs", Context.MODE_PRIVATE)
        if (!forceRedownload && DownloadUrlHistory.isDownloaded(prefs, rawUrl)) {
            log("> [!] Link sama terdeteksi (pernah diunduh sebelumnya).")
            AlertDialog.Builder(this)
                .setTitle("Link Sudah Pernah Diunduh")
                .setMessage("Link ini sama dengan yang sudah pernah diunduh sebelumnya:\n\n$rawUrl\n\nApakah Anda ingin mendownload lagi?")
                .setPositiveButton("Download Lagi") { _, _ ->
                    processDownload(isAudioOnly, forceRedownload = true)
                }
                .setNegativeButton("Batal") { _, _ ->
                    log("> Unduhan dibatalkan: link sudah pernah diunduh.")
                }
                .show()
            return
        }

        val detectedPlatform = if (selectedPlatformKey == "AUTO-DETECT") {
            val lower = rawUrl.lowercase()
            when {
                lower.contains("tiktok.com") || lower.contains("douyin.com") -> "TIKTOK"
                lower.contains("instagram.com") || lower.contains("instagr.am") -> "INSTAGRAM"
                lower.contains("youtube.com") || lower.contains("youtu.be") -> "YOUTUBE"
                lower.contains("twitter.com") || lower.contains("x.com") -> "TWITTER / X"
                lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") -> "FACEBOOK"
                else -> "DIRECT LINK"
            }
        } else {
            selectedPlatformKey
        }

        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        percentTextView.visibility = View.VISIBLE
        percentTextView.text = "RESOLVING..."
        downloadButton.isEnabled = false
        downloadAudioButton.isEnabled = false

        val selectedResolution = selectedQualityKey
        val qualityLabel = if (selectedResolution == "BEST") "MAKS" else selectedResolution
        log("> [1/3] Memproses: $detectedPlatform [$qualityLabel]\n> URL: $rawUrl")

        downloadScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) {
                    when (detectedPlatform) {
                        "TIKTOK" -> listOf(resolveTikTok(rawUrl, isAudioOnly, selectedResolution))
                        "INSTAGRAM" -> resolveInstagram(rawUrl, isAudioOnly)
                        "YOUTUBE" -> listOf(resolveYouTube(rawUrl, isAudioOnly, selectedResolution))
                        "TWITTER / X" -> resolveTwitter(rawUrl, isAudioOnly, selectedResolution)
                        "FACEBOOK" -> resolveFacebook(rawUrl, isAudioOnly, selectedResolution)
                        else -> listOf(MediaResult(rawUrl, "DirectMedia", "Kualitas asli tautan; tidak dikonversi."))
                    }
                }
                val selected = if (resolved.size > 1) chooseMediaItems(resolved, detectedPlatform) else resolved
                if (selected == null) {
                    percentTextView.text = "0/1 FILE"
                    log("> Download dibatalkan. Tidak ada file yang diunduh.")
                    return@launch
                }
                val saved = mutableListOf<SavedMedia>()
                val failures = mutableListOf<String>()
                var userCancelledTrim = 0
                val trimEnabled = !isAudioOnly && trimModeCheck.isChecked
                selected.forEachIndexed { index, media ->
                    log("> [2/3] Item ${index + 1}/${selected.size}\n> ${media.qualityDescription}\n> [3/3] Mengunduh dan memvalidasi format asli...")
                    try {
                        val result = if (trimEnabled) {
                            downloadStageAndTrim(media, index + 1, selected.size)
                        } else {
                            withContext(Dispatchers.IO) {
                                if (media.downloadUrl.isBlank()) throw IOException("Tautan media tidak tersedia.")
                                downloadStream(media, isAudioOnly, index + 1, selected.size)
                            }
                        }
                        if (result != null) {
                            saved.add(result)
                        } else {
                            userCancelledTrim++
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failures.add("Item ${media.itemNumber ?: index + 1}: ${e.message ?: "Unknown error"}")
                    }
                }
                percentTextView.text = "${saved.size}/${selected.size} FILE"
                val heading = when {
                    failures.isEmpty() && saved.isNotEmpty() -> "> SUCCESS!"
                    failures.isEmpty() && userCancelledTrim > 0 -> "> DIBATALKAN"
                    saved.isEmpty() -> "> [!] DOWNLOAD GAGAL"
                    else -> "> [!] SELESAI SEBAGIAN"
                }
                val details = saved.joinToString("\n") { "> ${it.format.uppercase()}: ${it.details}\n  ${it.location}" }
                val errors = failures.joinToString("\n") { "> [!] $it" }
                val cancelNote = if (userCancelledTrim > 0) "> $userCancelledTrim item dibatalkan saat pratinjau potong." else ""
                log(listOf(heading, "> Tersimpan ${saved.size}/${selected.size} file di Downloads/BrutalDownloader.", details, cancelNote, errors)
                    .filter { it.isNotBlank() }.joinToString("\n"))
                if (saved.isNotEmpty()) {
                    DownloadUrlHistory.recordDownloaded(prefs, rawUrl)
                    showImpactBanner(saved.last())
                } else if (userCancelledTrim == 0 || failures.isNotEmpty()) {
                    Toast.makeText(this@MainActivity, "Tersimpan ${saved.size}/${selected.size} file", Toast.LENGTH_LONG).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                percentTextView.text = "ERROR"
                log("> [!] ERROR: ${e.message ?: "Unknown error"}")
                Toast.makeText(this@MainActivity, "Gagal: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                progressBar.visibility = View.GONE
                downloadButton.isEnabled = true
                downloadAudioButton.isEnabled = true
            }
        }
    }

    private data class MediaResult(
        val downloadUrl: String,
        val fileStem: String,
        val qualityDescription: String,
        val kind: InstagramMediaKind? = null,
        val itemNumber: Int? = null,
        val audioDownloadUrl: String? = null
    )

    private data class SavedMedia(
        val location: String,
        val format: String,
        val details: String,
        val uri: Uri? = null
    )

    private suspend fun chooseMediaItems(items: List<MediaResult>, platformName: String): List<MediaResult>? {
        if (items.isEmpty()) throw IOException("Tidak ada foto/video $platformName yang dapat diunduh.")
        if (items.size == 1) return items
        progressBar.visibility = View.GONE
        percentTextView.text = "${items.size} ITEM DITEMUKAN"
        return suspendCancellableCoroutine { continuation ->
            val labels = arrayOf("UNDUH SEMUA (${items.size} ITEM)") + items.map {
                "ITEM ${it.itemNumber}: ${if (it.kind == InstagramMediaKind.PHOTO) "FOTO" else "VIDEO"}"
            }
            val dialog = AlertDialog.Builder(this)
                .setTitle("PILIH MEDIA $platformName")
                .setItems(labels) { _, position ->
                    if (continuation.isActive) {
                        continuation.resume(if (position == 0) items else listOf(items[position - 1]))
                    }
                }
                .setNegativeButton("BATAL") { _, _ ->
                    if (continuation.isActive) continuation.resume(null)
                }
                .setOnCancelListener {
                    if (continuation.isActive) continuation.resume(null)
                }
                .create()
            continuation.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            dialog.show()
        }
    }

    private suspend fun resolveTwitter(url: String, isAudioOnly: Boolean, resolution: String): List<MediaResult> {
        val cleanUrl = extractCleanUrl(url)
        val tweetId = Regex("""status(?:es)?/(\d+)""").find(cleanUrl)?.groupValues?.get(1)
            ?: throw IOException("Tautan Twitter / X tidak valid. Pastikan berisi tautan postingan/status.")

        val endpoints = listOf(
            "https://api.vxtwitter.com/Twitter/status/$tweetId",
            "https://api.fxtwitter.com/2/status/$tweetId"
        )
        var lastException: Exception? = null

        for (apiUrl in endpoints) {
            currentCoroutineContext().ensureActive()
            try {
                val request = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .build()

                return withResponse(request) { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code} dari $apiUrl")
                    val body = response.body?.string() ?: throw IOException("Respons kosong dari $apiUrl")
                    val json = JSONObject(body)

                    // 1. Check vxtwitter media_extended
                    val mediaExtended = json.optJSONArray("media_extended")
                    if (mediaExtended != null && mediaExtended.length() > 0) {
                        val results = mutableListOf<MediaResult>()
                        for (i in 0 until mediaExtended.length()) {
                            val item = mediaExtended.getJSONObject(i)
                            val itemUrl = item.optString("url")
                            if (itemUrl.isEmpty()) continue
                            val itemType = item.optString("type").lowercase()
                            val sizeObj = item.optJSONObject("size")
                            val w = sizeObj?.optInt("width", 0) ?: 0
                            val h = sizeObj?.optInt("height", 0) ?: 0
                            val isVideo = itemType == "video" || itemType == "gif"
                            val kind = if (isVideo) InstagramMediaKind.VIDEO else InstagramMediaKind.PHOTO
                            val desc = if (isVideo) {
                                if (w > 0 && h > 0) "Video Twitter/X [${w}x${h}]" else "Video Twitter/X [HD]"
                            } else {
                                "Foto Twitter/X [Original Quality]"
                            }
                            val prefix = if (isVideo) "Twitter_${tweetId}" else "Twitter_${tweetId}_photo"
                            results.add(
                                MediaResult(
                                    itemUrl,
                                    "${prefix}_${(i + 1).toString().padStart(2, '0')}",
                                    desc,
                                    kind,
                                    i + 1
                                )
                            )
                        }
                        if (results.isNotEmpty()) return@withResponse results
                    }

                    // 2. Check fxtwitter status.media or tweet.media
                    val status = json.optJSONObject("status") ?: json.optJSONObject("tweet") ?: json
                    val media = status.optJSONObject("media")
                        ?: throw IOException("Postingan Twitter/X ini tidak memiliki media video atau foto.")

                    val videos = media.optJSONArray("videos")
                    if (videos != null && videos.length() > 0) {
                        val results = mutableListOf<MediaResult>()
                        for (i in 0 until videos.length()) {
                            val v = videos.getJSONObject(i)
                            val formats = v.optJSONArray("formats") ?: v.optJSONArray("variants")
                            var chosenUrl = v.optString("url")
                            var chosenDesc = "Video Twitter/X [Original Quality]"

                            if (formats != null && formats.length() > 0) {
                                val mp4List = (0 until formats.length()).map { formats.getJSONObject(it) }
                                    .filter {
                                        val c = it.optString("container").lowercase()
                                        val ct = it.optString("content_type").lowercase()
                                        val u = it.optString("url").lowercase()
                                        c == "mp4" || ct == "video/mp4" || u.contains(".mp4")
                                    }
                                if (mp4List.isNotEmpty()) {
                                    val sorted = mp4List.sortedByDescending { it.optLong("bitrate", 0) }
                                    val selected = when {
                                        resolution.contains("BEST") -> sorted.first()
                                        resolution.contains("480") || resolution.contains("360") -> sorted.last()
                                        resolution.contains("720") -> sorted.firstOrNull { it.optInt("height", 0) <= 720 } ?: sorted.first()
                                        else -> sorted.first()
                                    }
                                    chosenUrl = selected.optString("url", chosenUrl)
                                    val bitrate = selected.optLong("bitrate", 0)
                                    val width = selected.optInt("width", 0)
                                    val height = selected.optInt("height", 0)
                                    chosenDesc = when {
                                        width > 0 && height > 0 -> "Video Twitter/X [${width}x${height}]"
                                        bitrate > 0 -> "Video Twitter/X [${bitrate / 1000} kbps]"
                                        else -> "Video Twitter/X"
                                    }
                                }
                            }
                            results.add(
                                MediaResult(
                                    chosenUrl,
                                    "Twitter_${tweetId}_${(i + 1).toString().padStart(2, '0')}",
                                    chosenDesc,
                                    InstagramMediaKind.VIDEO,
                                    i + 1
                                )
                            )
                        }
                        if (results.isNotEmpty()) return@withResponse results
                    }

                    // Photos in tweet
                    val photos = media.optJSONArray("photos")
                    if (photos != null && photos.length() > 0) {
                        val results = mutableListOf<MediaResult>()
                        for (i in 0 until photos.length()) {
                            val p = photos.getJSONObject(i)
                            val photoUrl = p.optString("url")
                            results.add(
                                MediaResult(
                                    photoUrl,
                                    "Twitter_${tweetId}_photo_${(i + 1).toString().padStart(2, '0')}",
                                    "Foto Twitter/X [Original Quality]",
                                    InstagramMediaKind.PHOTO,
                                    i + 1
                                )
                            )
                        }
                        return@withResponse results
                    }

                    throw IOException("Tidak ditemukan video atau foto pada postingan Twitter/X ini.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastException = e
            }
        }

        // Fallback: TwitSave, then TwitterVideoDownloader (handles age/sensitive-gated X videos)
        try {
            return resolveTwitterTwitSaveFallback(cleanUrl, tweetId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }

        return try {
            resolveTwitterVideoDownloaderFallback(cleanUrl, tweetId, resolution)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val detail = lastException?.message ?: e.message ?: "Unknown error"
            val hint = if (detail.contains("HTTP 404") || detail.contains("unavailable", ignoreCase = true)) {
                "Postingan Twitter/X tidak tersedia (mungkin akun diproteksi/private, dihapus, atau membutuhkan login)."
            } else {
                "Gagal mengekstrak Twitter/X: $detail"
            }
            throw IOException(hint, e)
        }
    }

    private suspend fun resolveTwitterTwitSaveFallback(url: String, tweetId: String): List<MediaResult> {
        val encodedUrl = URLEncoder.encode(url, "UTF-8")
        val request = Request.Builder()
            .url("https://twitsave.com/info?url=$encodedUrl")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            .build()
        return withResponse(request) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} dari TwitSave")
            val html = response.body?.string().orEmpty()
            val links = Regex("""href=["'](https://video\.twimg\.com/[^"']+)["']""").findAll(html)
                .map { it.groupValues[1] }
                .distinct()
                .toList()
            if (links.isEmpty()) throw IOException("TwitSave tidak menemukan tautan video.")
            val chosen = links.first()
            listOf(
                MediaResult(
                    chosen,
                    "Twitter_${tweetId}_01",
                    "Video Twitter/X dari TwitSave; kualitas asli.",
                    InstagramMediaKind.VIDEO,
                    1
                )
            )
        }
    }

    private suspend fun resolveTwitterVideoDownloaderFallback(
        url: String,
        tweetId: String,
        resolution: String
    ): List<MediaResult> {
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36"
        val getReq = Request.Builder()
            .url("https://twittervideodownloader.com/en")
            .header("User-Agent", ua)
            .build()
        val (tokens, cookieHeader) = withResponse(getReq) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} dari TwitterVideoDownloader")
            val html = response.body?.string().orEmpty()
            val parsed = TwitterVideoDownloaderParser.parseFormTokens(html)
            val cookies = response.headers("Set-Cookie")
                .mapNotNull { it.substringBefore(';').trim().takeIf { pair -> pair.contains('=') } }
                .joinToString("; ")
            parsed to cookies
        }

        val formBuilder = FormBody.Builder()
            .add("csrfmiddlewaretoken", tokens.csrfToken)
            .add("tweet", url)
        tokens.gqlToken?.let { formBuilder.add("gql", it) }

        val postBuilder = Request.Builder()
            .url("https://twittervideodownloader.com/download")
            .post(formBuilder.build())
            .header("User-Agent", ua)
            .header("Referer", "https://twittervideodownloader.com/en")
            .header("Origin", "https://twittervideodownloader.com")
        if (cookieHeader.isNotBlank()) {
            postBuilder.header("Cookie", cookieHeader)
        }

        return withResponse(postBuilder.build()) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} dari TwitterVideoDownloader")
            val html = response.body?.string().orEmpty()
            val choices = TwitterVideoDownloaderParser.parseVideos(html, resolution)
            choices.map { choice ->
                val desc = if (choice.width > 0 && choice.height > 0) {
                    "Video Twitter/X [${choice.width}x${choice.height}]"
                } else {
                    "Video Twitter/X [HD]"
                }
                MediaResult(
                    choice.url,
                    "Twitter_${tweetId}_${choice.videoIndex.toString().padStart(2, '0')}",
                    desc,
                    InstagramMediaKind.VIDEO,
                    choice.videoIndex
                )
            }
        }
    }

    private suspend fun resolveFacebook(url: String, isAudioOnly: Boolean, resolution: String): List<MediaResult> {
        val cleanUrl = extractCleanUrl(url)
        val shortcode = when {
            cleanUrl.contains("/watch") -> cleanUrl.substringAfter("v=").substringBefore("&").substringBefore("?").trim()
            cleanUrl.contains("/reel/") -> cleanUrl.substringAfter("/reel/").substringBefore("/").substringBefore("?").trim()
            cleanUrl.contains("/videos/") -> cleanUrl.substringAfter("/videos/").substringBefore("/").substringBefore("?").trim()
            else -> "fb_" + System.currentTimeMillis()
        }

        val requestBody = FormBody.Builder()
            .add("url", cleanUrl)
            .build()

        val request = Request.Builder()
            .url("https://snapsave.app/action.php")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36")
            .header("Referer", "https://snapsave.app/")
            .header("Origin", "https://snapsave.app")
            .post(requestBody)
            .build()

        var usedFallback = false
        val items = withResponse(request) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} dari resolver Facebook")
            val body = response.body?.string() ?: throw IOException("Respons kosong dari resolver Facebook")
            try {
                InstagramMediaParser.parseResponse(body)
            } catch (error: IOException) {
                null
            }
        } ?: run {
            usedFallback = true
            withContext(Dispatchers.Main) {
                log("> [!] SnapSave gagal; mencoba resolver cadangan Facebook.")
            }
            resolveFacebookFallback(cleanUrl)
        }

        val selectedItems = if (items.size > 1 && !resolution.contains("BEST") && resolution.contains("360")) {
            listOf(items.last())
        } else {
            items
        }

        return selectedItems.mapIndexed { index, item ->
            val kindLabel = if (item.kind == InstagramMediaKind.PHOTO) "Foto" else "Video"
            val description = if (usedFallback) {
                "$kindLabel Facebook dari resolver cadangan; kualitas asli."
            } else {
                "$kindLabel Facebook; kualitas asli tanpa re-encode."
            }
            MediaResult(
                item.url,
                "Facebook_${shortcode}_${(index + 1).toString().padStart(2, '0')}",
                description,
                item.kind,
                index + 1
            )
        }
    }

    private suspend fun resolveFacebookFallback(url: String): List<InstagramMediaItem> {
        val form = FormBody.Builder().add("URLz", url).build()
        val request = Request.Builder()
            .url("https://fdown.net/download.php")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .header("Referer", "https://fdown.net/")
            .post(form)
            .build()
        return withResponse(request) { response ->
            if (response.isSuccessful) {
                val html = response.body?.string().orEmpty()
                val hd = Regex("""id=["']hdlink["']\s+href=["']([^"']+)["']""").find(html)?.groupValues?.get(1)
                val sd = Regex("""id=["']sdlink["']\s+href=["']([^"']+)["']""").find(html)?.groupValues?.get(1)
                val link = hd ?: sd
                if (!link.isNullOrBlank()) {
                    return@withResponse listOf(InstagramMediaItem(link.replace("&amp;", "&"), InstagramMediaKind.VIDEO))
                }
            }
            resolveInstagramFallback(url)
        }
    }

    private suspend fun resolveTikTok(url: String, isAudio: Boolean, resolution: String): MediaResult {
        val apiUrl = "https://www.tikwm.com/api/?url=" + URLEncoder.encode(url, "UTF-8") + "&hd=1"
        val request = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", "Mozilla/5.0")
            .build()

        withResponse(request) { response ->
            if (!response.isSuccessful) throw Exception("TikWM HTTP ${response.code}")
            val body = response.body?.string() ?: throw Exception("Empty response from TikWM")
            val json = JSONObject(body)
            val code = json.optInt("code", -1)
            if (code != 0) {
                val msg = json.optString("msg", "Gagal memproses TikTok")
                throw Exception(msg)
            }
            val data = json.getJSONObject("data")
            val title = data.optString("title", "tiktok_video")
                .replace("[^a-zA-Z0-9_-]".toRegex(), "_")
                .take(30)

            if (isAudio) {
                val musicUrl = data.optString("music")
                return MediaResult(musicUrl, "TikTok_Audio_$title", "Audio asli dari sumber; format diperiksa saat download.")
            }

            val hdPlay = data.optString("hdplay")
            val play = data.optString("play")

            val useHd = resolution.contains("BEST", ignoreCase = true) && hdPlay.isNotBlank()
            val videoUrl = if (useHd) hdPlay else play.ifBlank { hdPlay }
            val description = if (useHd) {
                "Varian HD dari TikWM; resolusi aktual diperiksa setelah download."
            } else {
                "Kualitas asli TikWM; pilihan resolusi spesifik tidak tersedia dan tidak dikonversi."
            }
            return MediaResult(videoUrl, "TikTok_$title", description)
        }
    }


    private suspend fun resolveInstagram(url: String, isAudioOnly: Boolean): List<MediaResult> {
        if (isAudioOnly) {
            throw IOException("Resolver Instagram belum menyediakan audio terpisah. Unduh video; konversi MP3 belum didukung.")
        }
        val cleanUrl = extractCleanUrl(url).substringBefore('?').substringBefore('#')
        val shortcode = when {
            cleanUrl.contains("/reel/") -> cleanUrl.substringAfter("/reel/").substringBefore("/").substringBefore("?").trim()
            cleanUrl.contains("/p/") -> cleanUrl.substringAfter("/p/").substringBefore("/").substringBefore("?").trim()
            else -> "media_" + System.currentTimeMillis()
        }

        val requestBody = FormBody.Builder()
            .add("url", cleanUrl)
            .build()

        val request = Request.Builder()
            .url("https://snapsave.app/action.php")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36")
            .header("Referer", "https://snapsave.app/")
            .header("Origin", "https://snapsave.app")
            .post(requestBody)
            .build()

        var usedFallback = false
        val items = withResponse(request) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code} dari resolver Instagram")
            val body = response.body?.string() ?: throw IOException("Respons kosong dari resolver Instagram")
            try {
                InstagramMediaParser.parseResponse(body)
            } catch (error: IOException) {
                // A successful resolver response can contain a download button without a media URL.
                null
            }
        } ?: run {
            usedFallback = true
            withContext(Dispatchers.Main) {
                log("> [!] SnapSave tidak menyediakan tautan valid; mencoba resolver cadangan curl-x.com.")
            }
            resolveInstagramFallback(cleanUrl)
        }
        return items.mapIndexed { index, item ->
            val kindLabel = if (item.kind == InstagramMediaKind.PHOTO) "Foto" else "Video"
            val description = if (usedFallback) {
                "$kindLabel Instagram dari resolver cadangan; kualitas sesuai sumber, tanpa konversi."
            } else {
                "$kindLabel asli Instagram; tanpa konversi atau perubahan resolusi."
            }
            MediaResult(
                item.url,
                "Instagram_${shortcode}_${(index + 1).toString().padStart(2, '0')}",
                description,
                item.kind,
                index + 1
            )
        }
    }

    private suspend fun resolveInstagramFallback(url: String): List<InstagramMediaItem> {
        val request = Request.Builder()
            .url("https://www.curl-x.com/api/extract")
            .header("User-Agent", "Mozilla/5.0")
            .post(JSONObject().put("url", url).toString().toRequestBody("application/json".toMediaType()))
            .build()
        return withResponse(request) { response ->
            if (!response.isSuccessful) {
                val reason = if (response.code == 429) "Batas permintaan tercapai; tunggu lalu coba lagi." else
                    "HTTP ${response.code}; coba lagi nanti."
                throw IOException("SnapSave tidak menyediakan tautan video. Resolver cadangan gagal: $reason")
            }
            val body = response.body?.string()
                ?: throw IOException("Respons resolver Instagram cadangan kosong; coba lagi nanti.")
            InstagramFallbackParser.parseResponse(body, url)
        }
    }

    @Synchronized
    private fun ensureNewPipeInitialized() {
        if (!newPipeInitialized) {
            NewPipe.init(NewPipeDownloader(client))
            newPipeInitialized = true
        }
    }

    private suspend fun resolveYouTube(url: String, isAudio: Boolean, resolution: String): MediaResult {
        val videoId = YouTubeStreamParser.extractVideoId(url)
            ?: throw IOException("Tautan YouTube tidak valid")
        val targetHeight = when {
            resolution.contains("BEST") || resolution.contains("MAKS") -> null
            resolution.contains("1080") -> 1080
            resolution.contains("720") -> 720
            resolution.contains("480") -> 480
            else -> 360
        }
        val errors = mutableListOf<String>()

        // 1. Primary: Direct on-device extraction via NewPipeExtractor
        try {
            currentCoroutineContext().ensureActive()
            ensureNewPipeInitialized()
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            val extractor = ServiceList.YouTube.getStreamExtractor(watchUrl)
            extractor.fetchPage()

            val muxedVideos = extractor.videoStreams.mapNotNull { stream ->
                if (!stream.isUrl || stream.content.isBlank()) return@mapNotNull null
                val fmt = stream.format ?: return@mapNotNull null
                if (fmt != NewPipeMediaFormat.MPEG_4) return@mapNotNull null
                val height = Regex("(\\d+)").find(stream.getResolution())?.groupValues?.get(1)?.toIntOrNull() ?: 0
                if (height > 0) YouTubeCandidate(height, stream.content, stream.bitrate.toLong(), isH264 = true) else null
            }

            val adaptiveVideos = extractor.videoOnlyStreams.mapNotNull { stream ->
                if (!stream.isUrl || stream.content.isBlank()) return@mapNotNull null
                val fmt = stream.format ?: return@mapNotNull null
                if (fmt != NewPipeMediaFormat.MPEG_4) return@mapNotNull null
                val codecStr = stream.codec.orEmpty().lowercase()
                if (codecStr.contains("av01")) return@mapNotNull null
                val height = Regex("(\\d+)").find(stream.getResolution())?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val isH264 = codecStr.contains("avc1") || (!codecStr.contains("vp9") && !codecStr.contains("vp09"))
                if (height > 0) YouTubeCandidate(height, stream.content, stream.bitrate.toLong(), isH264 = isH264) else null
            }

            val audioStreams = extractor.audioStreams.mapNotNull { stream ->
                if (!stream.isUrl || stream.content.isBlank()) return@mapNotNull null
                val fmt = stream.format ?: return@mapNotNull null
                val isM4a = fmt == NewPipeMediaFormat.M4A
                if (!isM4a && fmt != NewPipeMediaFormat.WEBMA && fmt != NewPipeMediaFormat.WEBMA_OPUS) {
                    return@mapNotNull null
                }
                YouTubeAudioCandidate(stream.content, stream.averageBitrate.toLong(), isM4a = isM4a)
            }

            val resolved = YouTubeStreamParser.selectStream(
                muxedVideos = muxedVideos,
                adaptiveVideos = adaptiveVideos,
                audioStreams = audioStreams,
                isAudioOnly = isAudio,
                targetHeight = targetHeight
            )
            val stem = if (isAudio) "YouTube_Audio_$videoId" else "YouTube_$videoId"
            return MediaResult(
                downloadUrl = resolved.videoUrl,
                fileStem = stem,
                qualityDescription = resolved.description,
                audioDownloadUrl = resolved.audioUrl
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            errors.add("Direct: ${e.message ?: e::class.java.simpleName}")
        }

        // 2. Fallback: Live Invidious instances (supporting local=true proxy & adaptive muxing)
        val instances = arrayOf(
            "https://yt.chocolatemoo53.com",
            "https://inv.nadeko.net",
            "https://yewtu.be"
        )
        for (host in instances) {
            currentCoroutineContext().ensureActive()
            try {
                val req = Request.Builder()
                    .url("$host/api/v1/videos/$videoId")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()
                return withResponse(req) { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body?.string() ?: throw IOException("Respons kosong")
                    val resolved = YouTubeStreamParser.parseInvidiousResponse(
                        host = host,
                        videoId = videoId,
                        jsonBody = body,
                        isAudioOnly = isAudio,
                        targetHeight = targetHeight
                    )
                    val stem = if (isAudio) "YouTube_Audio_$videoId" else "YouTube_$videoId"
                    MediaResult(
                        downloadUrl = resolved.videoUrl,
                        fileStem = stem,
                        qualityDescription = resolved.description,
                        audioDownloadUrl = resolved.audioUrl
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val label = host.removePrefix("https://")
                errors.add("$label: ${e.message ?: e::class.java.simpleName}")
            }
        }
        throw IOException("Gagal mengekstrak YouTube (${errors.joinToString("; ")})")
    }

    private suspend inline fun <T> withResponse(request: Request, block: (okhttp3.Response) -> T): T {
        val call = client.newCall(request)
        // execute()/stream reads block IO threads; a sibling job cancels the socket on cancellation.
        val cancellationWatcher = CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        return try {
            currentCoroutineContext().ensureActive()
            call.execute().use(block)
        } finally {
            cancellationWatcher.cancel()
        }
    }

    private suspend fun downloadStream(
        media: MediaResult,
        audioOnly: Boolean,
        itemPosition: Int,
        itemCount: Int
    ): SavedMedia {
        if (!audioOnly && !media.audioDownloadUrl.isNullOrBlank()) {
            return downloadAndMuxStream(media, media.audioDownloadUrl, itemPosition, itemCount)
        }
        val request = Request.Builder()
            .url(media.downloadUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .build()
        withResponse(request) { response ->
            if (response.code != 200) throw IOException("HTTP ${response.code}: stream lengkap tidak tersedia.")
            val body = response.body ?: throw IOException("Respons media kosong.")
            val contentLength = body.contentLength()
            body.byteStream().buffered().use { input ->
                input.mark(4096)
                val header = ByteArray(4096)
                var headerSize = 0
                while (headerSize < header.size) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(header, headerSize, header.size - headerSize)
                    if (count == -1) break
                    headerSize += count
                }
                input.reset()
                val format = MediaDownloadPolicy.detectFormat(header.copyOf(headerSize), audioOnly)
                if (media.kind == InstagramMediaKind.PHOTO && !format.mimeType.startsWith("image/")) {
                    throw IOException("Item Instagram ditandai sebagai foto tetapi sumber tidak mengirim gambar yang didukung.")
                }
                if (media.kind == InstagramMediaKind.VIDEO && !format.mimeType.startsWith("video/")) {
                    throw IOException("Item Instagram ditandai sebagai video tetapi sumber tidak mengirim video yang didukung.")
                }
                val fileName = "${media.fileStem}.${format.extension}"
                currentCoroutineContext().ensureActive()
                DownloadStorage(this@MainActivity).create(fileName, format.mimeType).use { pending ->
                    withContext(Dispatchers.Main) {
                        progressBar.visibility = View.VISIBLE
                        progressBar.isIndeterminate = contentLength <= 0
                        progressBar.max = 100
                        progressBar.progress = 0
                        percentTextView.text = "$itemPosition/$itemCount DOWNLOADING..."
                    }
                    var bytesCopied = 0L
                    var lastUpdate = 0L
                    pending.outputStream.use { output ->
                        val buffer = ByteArray(8 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            output.write(buffer, 0, count)
                            bytesCopied += count
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate > 250) {
                                lastUpdate = now
                                withContext(Dispatchers.Main) {
                                    val progress = if (contentLength > 0) {
                                        ((bytesCopied.toDouble() / contentLength) * 100).toInt().coerceIn(0, 100)
                                    } else null
                                    if (progress != null) {
                                        progressBar.progress = progress
                                        percentTextView.animate()
                                            .scaleX(1.18f)
                                            .scaleY(1.18f)
                                            .setDuration(60)
                                            .withEndAction {
                                                percentTextView.animate().scaleX(1.0f).scaleY(1.0f).setDuration(80).start()
                                            }
                                            .start()
                                    }
                                    percentTextView.text = "$itemPosition/$itemCount " + (progress?.let { "$it%" } ?: "${bytesCopied / 1024} KB")
                                    statusTextView.text = "> ITEM $itemPosition/$itemCount: ${bytesCopied / 1024} KB\n> Format: ${format.extension.uppercase()}\n> ${media.qualityDescription}"
                                }
                            }
                        }
                    }
                    MediaDownloadPolicy.requireComplete(contentLength, bytesCopied)
                    currentCoroutineContext().ensureActive()
                    withContext(Dispatchers.Main) { percentTextView.text = "VALIDATING..." }
                    val actualQuality = if (format.mimeType.startsWith("image/")) {
                        ImageMediaValidator.validate(this@MainActivity, pending.uri, format)
                    } else {
                        validateMedia(pending.uri, format, audioOnly)
                    }
                    currentCoroutineContext().ensureActive()
                    val location = pending.publish()
                    return SavedMedia(location, format.extension, actualQuality, pending.uri)
                }
            }
        }
    }

    private suspend fun downloadAndMuxStream(
        media: MediaResult,
        audioUrl: String,
        itemPosition: Int,
        itemCount: Int
    ): SavedMedia {
        val tempId = java.util.UUID.randomUUID().toString()
        val videoTemp = File(cacheDir, "mux_v_$tempId.mp4")
        val audioTemp = File(cacheDir, "mux_a_$tempId.m4a")
        val muxedTemp = File(cacheDir, "mux_out_$tempId.mp4")
        try {
            downloadToTempFile(
                url = media.downloadUrl,
                dest = videoTemp,
                audioOnly = false,
                stageLabel = "VIDEO",
                progressStart = 0,
                progressSpan = 65,
                media = media,
                itemPosition = itemPosition,
                itemCount = itemCount
            )
            downloadToTempFile(
                url = audioUrl,
                dest = audioTemp,
                audioOnly = true,
                stageLabel = "AUDIO",
                progressStart = 65,
                progressSpan = 25,
                media = media,
                itemPosition = itemPosition,
                itemCount = itemCount
            )

            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.Main) {
                progressBar.isIndeterminate = true
                percentTextView.text = "MUXING MP4..."
                statusTextView.text = "> ITEM $itemPosition/$itemCount: Menggabungkan video & audio...\n> ${media.qualityDescription}"
            }
            muxMp4Tracks(videoTemp, audioTemp, muxedTemp)

            currentCoroutineContext().ensureActive()
            val mp4Format = DownloadFormat("mp4", "video/mp4")
            return publishTempFile(muxedTemp, media.fileStem, mp4Format, audioOnly = false)
        } finally {
            videoTemp.delete()
            audioTemp.delete()
            muxedTemp.delete()
        }
    }

    private suspend fun publishTempFile(
        sourceFile: File,
        fileStem: String,
        format: DownloadFormat,
        audioOnly: Boolean
    ): SavedMedia {
        DownloadStorage(this@MainActivity).create("$fileStem.${format.extension}", format.mimeType).use { pending ->
            pending.outputStream.use { output ->
                sourceFile.inputStream().use { input ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            withContext(Dispatchers.Main) { percentTextView.text = "VALIDATING..." }
            val actualQuality = if (format.mimeType.startsWith("image/")) {
                ImageMediaValidator.validate(this@MainActivity, pending.uri, format)
            } else {
                validateMedia(pending.uri, format, audioOnly)
            }
            currentCoroutineContext().ensureActive()
            val location = pending.publish()
            return SavedMedia(location, format.extension, actualQuality, pending.uri)
        }
    }

    private sealed interface TrimDecision {
        data class Export(val segments: List<TrimRange>) : TrimDecision
        data object SaveFull : TrimDecision
        data object Cancel : TrimDecision
    }

    private suspend fun downloadStageAndTrim(
        media: MediaResult,
        itemPosition: Int,
        itemCount: Int
    ): SavedMedia? {
        if (media.downloadUrl.isBlank()) throw IOException("Tautan media tidak tersedia.")
        val tempId = java.util.UUID.randomUUID().toString()
        val stagedFile = File(cacheDir, "stage_$tempId.tmp")
        val videoTemp = File(cacheDir, "mux_v_$tempId.mp4")
        val audioTemp = File(cacheDir, "mux_a_$tempId.m4a")
        val trimmedFile = File(cacheDir, "trim_$tempId.mp4")
        try {
            val format = withContext(Dispatchers.IO) {
                if (!media.audioDownloadUrl.isNullOrBlank()) {
                    downloadToTempFile(
                        url = media.downloadUrl,
                        dest = videoTemp,
                        audioOnly = false,
                        stageLabel = "VIDEO",
                        progressStart = 0,
                        progressSpan = 65,
                        media = media,
                        itemPosition = itemPosition,
                        itemCount = itemCount
                    )
                    downloadToTempFile(
                        url = media.audioDownloadUrl,
                        dest = audioTemp,
                        audioOnly = true,
                        stageLabel = "AUDIO",
                        progressStart = 65,
                        progressSpan = 25,
                        media = media,
                        itemPosition = itemPosition,
                        itemCount = itemCount
                    )
                    withContext(Dispatchers.Main) {
                        progressBar.isIndeterminate = true
                        percentTextView.text = "MENYIAPKAN PREVIEW..."
                        statusTextView.text = "> ITEM $itemPosition/$itemCount: Menggabungkan video & audio untuk pratinjau..."
                    }
                    muxMp4Tracks(videoTemp, audioTemp, stagedFile)
                    DownloadFormat("mp4", "video/mp4")
                } else {
                    val detected = downloadToTempFile(
                        url = media.downloadUrl,
                        dest = stagedFile,
                        audioOnly = false,
                        stageLabel = "VIDEO",
                        progressStart = 0,
                        progressSpan = 100,
                        media = media,
                        itemPosition = itemPosition,
                        itemCount = itemCount
                    )
                    if (media.kind == InstagramMediaKind.PHOTO && !detected.mimeType.startsWith("image/")) {
                        throw IOException("Item ditandai sebagai foto tetapi sumber tidak mengirim gambar yang didukung.")
                    }
                    if (media.kind == InstagramMediaKind.VIDEO && !detected.mimeType.startsWith("video/")) {
                        throw IOException("Item ditandai sebagai video tetapi sumber tidak mengirim video yang didukung.")
                    }
                    detected
                }
            }

            if (!format.mimeType.startsWith("video/")) {
                return withContext(Dispatchers.IO) {
                    publishTempFile(stagedFile, media.fileStem, format, audioOnly = false)
                }
            }

            progressBar.visibility = View.GONE
            percentTextView.text = "PREVIEW"
            val decision = showVideoTrimDialog(stagedFile)
            progressBar.visibility = View.VISIBLE

            return when (decision) {
                is TrimDecision.Cancel -> null
                is TrimDecision.SaveFull -> withContext(Dispatchers.IO) {
                    publishTempFile(stagedFile, media.fileStem, format, audioOnly = false)
                }
                is TrimDecision.Export -> {
                    val durationMs = readVideoDurationMs(stagedFile)
                    val segments = decision.segments
                    if (segments.size == 1 && durationMs > 0L && VideoTrimHelper.isFullClip(durationMs, segments[0])) {
                        withContext(Dispatchers.IO) {
                            publishTempFile(stagedFile, media.fileStem, format, audioOnly = false)
                        }
                    } else {
                        val summary = segments.joinToString(", ") {
                            "${VideoTrimHelper.formatTimestamp(it.startMs)}–${VideoTrimHelper.formatTimestamp(it.endMs)}"
                        }
                        log("> Mengekspor ${segments.size} klip ($summary)...")
                        exportTimelineWithTransformer(stagedFile, trimmedFile, segments)
                        withContext(Dispatchers.IO) {
                            val mp4Format = DownloadFormat("mp4", "video/mp4")
                            publishTempFile(trimmedFile, "${media.fileStem}_edit", mp4Format, audioOnly = false)
                        }
                    }
                }
            }
        } finally {
            stagedFile.delete()
            videoTemp.delete()
            audioTemp.delete()
            trimmedFile.delete()
        }
    }

    private fun readVideoDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun showVideoTrimDialog(videoFile: File): TrimDecision {
        val initialDurationMs = readVideoDurationMs(videoFile).coerceAtLeast(1000L)
        return suspendCancellableCoroutine { continuation ->
            val dialog = Dialog(this)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            val view = layoutInflater.inflate(R.layout.dialog_video_trim, null)
            dialog.setContentView(view)
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            dialog.setCancelable(true)

            val playerView = view.findViewById<PlayerView>(R.id.trimPlayerView)
            val playheadBadge = view.findViewById<TextView>(R.id.trimPlayheadBadge)
            val clipSummaryText = view.findViewById<TextView>(R.id.trimClipSummaryText)
            val playPauseButton = view.findViewById<TextView>(R.id.trimPlayPauseButton)
            val stepBackButton = view.findViewById<TextView>(R.id.trimStepBackButton)
            val stepForwardButton = view.findViewById<TextView>(R.id.trimStepForwardButton)
            val zoomButton = view.findViewById<TextView>(R.id.trimZoomButton)
            val selectedClipInfo = view.findViewById<TextView>(R.id.trimSelectedClipInfo)
            val timelineView = view.findViewById<CapCutTimelineView>(R.id.trimTimelineView)
            val splitBtn = view.findViewById<TextView>(R.id.trimSplitButton)
            val deleteBtn = view.findViewById<TextView>(R.id.trimDeleteClipButton)
            val undoBtn = view.findViewById<TextView>(R.id.trimUndoButton)
            val saveCutBtn = view.findViewById<TextView>(R.id.trimSaveCutButton)
            val saveFullBtn = view.findViewById<TextView>(R.id.trimSaveFullButton)
            val cancelBtn = view.findViewById<TextView>(R.id.trimCancelButton)

            val editor = VideoTimelineEditor(initialDurationMs)
            val zoomLevels = floatArrayOf(1f, 2f, 4f)
            var zoomIndex = 0
            var userScrubbing = false

            timelineView.editor = editor
            timelineView.loadThumbnails(videoFile, initialDurationMs, count = 12)

            fun syncTimelineUi(currentPosMs: Long = timelineView.playheadMs) {
                val keptMs = editor.keptDurationMs()
                clipSummaryText.text = "AKTIF: ${VideoTrimHelper.formatTimestamp(keptMs)} / ${VideoTrimHelper.formatTimestamp(editor.durationMs)}"
                val clip = editor.selectedClip()
                if (clip != null) {
                    val stateLabel = if (clip.deleted) "DIHAPUS" else "DISIMPAN"
                    selectedClipInfo.text = "KLIP #${editor.selectedClipIndex + 1}: " +
                        "${VideoTrimHelper.formatTimestamp(clip.startMs)} – ${VideoTrimHelper.formatTimestamp(clip.endMs)} ($stateLabel)"
                    deleteBtn.text = if (clip.deleted) "♻ PULIHKAN" else "🗑 HAPUS"
                }
                val canSplit = editor.canSplitAt(currentPosMs)
                splitBtn.alpha = if (canSplit) 1f else 0.45f
                splitBtn.isEnabled = canSplit
                val canDel = editor.canToggleDeleteSelected()
                deleteBtn.alpha = if (canDel) 1f else 0.45f
                deleteBtn.isEnabled = canDel
                val canUndo = editor.canUndo()
                undoBtn.alpha = if (canUndo) 1f else 0.45f
                undoBtn.isEnabled = canUndo
                timelineView.invalidate()
            }

            val player = ExoPlayer.Builder(this).build()
            playerView.player = player
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
            player.prepare()
            player.playWhenReady = true
            syncTimelineUi(0L)

            val handler = android.os.Handler(mainLooper)
            val ticker = object : Runnable {
                override fun run() {
                    if (!dialog.isShowing) return
                    val rawPos = player.currentPosition.coerceIn(0L, editor.durationMs)
                    if (!userScrubbing && player.isPlaying) {
                        val jumpTo = editor.nextKeptPlaybackPosition(rawPos)
                        if (jumpTo != null) {
                            player.seekTo(jumpTo)
                            timelineView.playheadMs = jumpTo
                        } else {
                            timelineView.playheadMs = rawPos
                        }
                    }
                    val shown = timelineView.playheadMs
                    playheadBadge.text = "${VideoTrimHelper.formatTimestamp(shown)} / ${VideoTrimHelper.formatTimestamp(editor.durationMs)}"
                    playPauseButton.text = if (player.isPlaying) "⏸ JEDA" else "▶ PUTAR"
                    val canSplit = editor.canSplitAt(shown)
                    splitBtn.alpha = if (canSplit) 1f else 0.45f
                    splitBtn.isEnabled = canSplit
                    handler.postDelayed(this, 80L)
                }
            }

            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY && player.duration > 0L && player.duration != editor.durationMs) {
                        editor.resetDuration(player.duration)
                        timelineView.loadThumbnails(videoFile, editor.durationMs, count = 12)
                        syncTimelineUi(0L)
                    }
                }
            })

            timelineView.onScrub = { ms, _ ->
                userScrubbing = true
                player.pause()
                player.seekTo(ms)
                editor.selectClipAt(ms)
                syncTimelineUi(ms)
                userScrubbing = false
            }
            timelineView.onClipTapped = {
                syncTimelineUi(timelineView.playheadMs)
            }

            playPauseButton.setOnClickListener {
                if (player.isPlaying) {
                    player.pause()
                } else {
                    val jumpTo = editor.nextKeptPlaybackPosition(timelineView.playheadMs)
                    if (jumpTo != null) {
                        player.seekTo(jumpTo)
                        timelineView.playheadMs = jumpTo
                    }
                    player.play()
                }
            }

            fun stepBy(deltaMs: Long) {
                player.pause()
                val next = (timelineView.playheadMs + deltaMs).coerceIn(0L, editor.durationMs)
                player.seekTo(next)
                timelineView.playheadMs = next
                editor.selectClipAt(next)
                syncTimelineUi(next)
            }

            stepBackButton.setOnClickListener { stepBy(-500L) }
            stepForwardButton.setOnClickListener { stepBy(500L) }

            zoomButton.setOnClickListener {
                zoomIndex = (zoomIndex + 1) % zoomLevels.size
                val factor = zoomLevels[zoomIndex]
                timelineView.zoomFactor = factor
                zoomButton.text = "ZOOM ${factor.toInt()}x"
            }

            splitBtn.setOnClickListener {
                val pos = timelineView.playheadMs
                if (editor.splitAt(pos)) {
                    syncTimelineUi(pos)
                }
            }

            deleteBtn.setOnClickListener {
                if (editor.toggleDeleteSelected()) {
                    val jumpTo = editor.nextKeptPlaybackPosition(timelineView.playheadMs)
                    if (jumpTo != null) {
                        player.seekTo(jumpTo)
                        timelineView.playheadMs = jumpTo
                    }
                    syncTimelineUi(timelineView.playheadMs)
                }
            }

            undoBtn.setOnClickListener {
                if (editor.undo()) {
                    syncTimelineUi(timelineView.playheadMs)
                }
            }

            fun finishWith(decision: TrimDecision) {
                if (continuation.isActive) continuation.resume(decision)
                dialog.dismiss()
            }

            saveCutBtn.setOnClickListener {
                val segments = editor.exportSegments()
                if (segments.isEmpty()) {
                    Toast.makeText(this, "Minimal 1 klip harus dipertahankan.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                finishWith(TrimDecision.Export(segments))
            }
            saveFullBtn.setOnClickListener { finishWith(TrimDecision.SaveFull) }
            cancelBtn.setOnClickListener { finishWith(TrimDecision.Cancel) }
            dialog.setOnCancelListener { finishWith(TrimDecision.Cancel) }
            dialog.setOnDismissListener {
                handler.removeCallbacks(ticker)
                player.release()
            }
            continuation.invokeOnCancellation {
                runOnUiThread {
                    handler.removeCallbacks(ticker)
                    player.release()
                    if (dialog.isShowing) dialog.dismiss()
                }
            }
            dialog.show()
            handler.post(ticker)
        }
    }

    private fun hasAudioTrack(file: File): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).any { idx ->
                val mime = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME).orEmpty()
                mime.startsWith("audio/")
            }
        } catch (_: Exception) {
            true
        } finally {
            runCatching { extractor.release() }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun exportTimelineWithTransformer(
        inputFile: File,
        outputFile: File,
        segments: List<TrimRange>
    ) = withContext(Dispatchers.Main) {
        progressBar.isIndeterminate = false
        progressBar.max = 100
        progressBar.progress = 0
        percentTextView.text = "EKSPOR 0%"
        statusTextView.text = "> Mengekspor ${segments.size} klip dengan Media3 Transformer..."

        val editedItems = segments.map { segment ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(inputFile))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(segment.startMs)
                        .setEndPositionMs(segment.endMs)
                        .build()
                )
                .build()
            EditedMediaItem.Builder(mediaItem).build()
        }
        val sequence = if (hasAudioTrack(inputFile)) {
            EditedMediaItemSequence.withAudioAndVideoFrom(editedItems)
        } else {
            EditedMediaItemSequence.withVideoFrom(editedItems)
        }
        val composition = Composition.Builder(sequence).build()

        suspendCancellableCoroutine<Unit> { continuation ->
            val handler = android.os.Handler(mainLooper)
            val progressHolder = ProgressHolder()
            lateinit var transformer: Transformer
            val poller = object : Runnable {
                override fun run() {
                    if (!continuation.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        val pct = progressHolder.progress.coerceIn(0, 99)
                        progressBar.progress = pct
                        percentTextView.text = "EKSPOR $pct%"
                    }
                    handler.postDelayed(this, 150L)
                }
            }

            transformer = Transformer.Builder(this@MainActivity)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        handler.removeCallbacks(poller)
                        progressBar.progress = 100
                        percentTextView.text = "EKSPOR 100%"
                        if (continuation.isActive) continuation.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        handler.removeCallbacks(poller)
                        if (continuation.isActive) {
                            continuation.resumeWith(
                                Result.failure(IOException("Gagal mengekspor video: ${exportException.message ?: "ExportError"}", exportException))
                            )
                        }
                    }
                })
                .build()

            continuation.invokeOnCancellation {
                handler.removeCallbacks(poller)
                runCatching { transformer.cancel() }
            }

            transformer.start(composition, outputFile.absolutePath)
            handler.post(poller)
        }
    }

    private suspend fun downloadToTempFile(
        url: String,
        dest: File,
        audioOnly: Boolean,
        stageLabel: String,
        progressStart: Int,
        progressSpan: Int,
        media: MediaResult,
        itemPosition: Int,
        itemCount: Int
    ): DownloadFormat {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .build()
        return withResponse(request) { response ->
            if (response.code != 200 && response.code != 206) {
                throw IOException("HTTP ${response.code}: stream $stageLabel tidak tersedia.")
            }
            val body = response.body ?: throw IOException("Respons $stageLabel kosong.")
            val contentLength = body.contentLength()
            body.byteStream().buffered().use { input ->
                input.mark(4096)
                val header = ByteArray(4096)
                var headerSize = 0
                while (headerSize < header.size) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(header, headerSize, header.size - headerSize)
                    if (count == -1) break
                    headerSize += count
                }
                input.reset()
                val detected = MediaDownloadPolicy.detectFormat(header.copyOf(headerSize), audioOnly)

                withContext(Dispatchers.Main) {
                    progressBar.visibility = View.VISIBLE
                    progressBar.isIndeterminate = contentLength <= 0
                    progressBar.max = 100
                    progressBar.progress = progressStart
                    percentTextView.text = "$itemPosition/$itemCount $stageLabel..."
                }
                var bytesCopied = 0L
                var lastUpdate = 0L
                dest.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        bytesCopied += count
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate > 250) {
                            lastUpdate = now
                            withContext(Dispatchers.Main) {
                                val pct = if (contentLength > 0) {
                                    (progressStart + ((bytesCopied.toDouble() / contentLength) * progressSpan)).toInt().coerceIn(0, 99)
                                } else null
                                if (pct != null) {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = pct
                                }
                                percentTextView.text = pct?.let { "$it%" } ?: "$stageLabel ${bytesCopied / 1024} KB"
                                statusTextView.text = "> ITEM $itemPosition/$itemCount [$stageLabel]: ${bytesCopied / 1024} KB\n> ${media.qualityDescription}"
                            }
                        }
                    }
                }
                MediaDownloadPolicy.requireComplete(contentLength, bytesCopied)
                detected
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun muxMp4Tracks(videoFile: File, audioFile: File, outputFile: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: Mp4Muxer? = null
        var outputStream: java.io.FileOutputStream? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoSrcIndex = (0 until videoExtractor.trackCount).firstOrNull {
                videoExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IOException("Stream video tidak berisi track video yang valid.")

            val audioSrcIndex = (0 until audioExtractor.trackCount).firstOrNull {
                audioExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("Stream audio tidak berisi track audio yang valid.")

            val videoFormat = videoExtractor.getTrackFormat(videoSrcIndex)
            val audioFormat = audioExtractor.getTrackFormat(audioSrcIndex)
            videoExtractor.selectTrack(videoSrcIndex)
            audioExtractor.selectTrack(audioSrcIndex)

            val fos = java.io.FileOutputStream(outputFile)
            outputStream = fos
            val activeMuxer = Mp4Muxer.Builder(fos).build()
            muxer = activeMuxer
            val videoDstIndex = activeMuxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(videoFormat))
            val audioDstIndex = activeMuxer.addTrack(MediaFormatUtil.createFormatFromMediaFormat(audioFormat))

            copyMuxTrack(videoExtractor, videoFormat, activeMuxer, videoDstIndex)
            copyMuxTrack(audioExtractor, audioFormat, activeMuxer, audioDstIndex)

            activeMuxer.close()
            muxer = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Gagal menggabungkan video & audio YouTube: ${e.message}", e)
        } finally {
            try { muxer?.close() } catch (_: Exception) {}
            try { outputStream?.close() } catch (_: Exception) {}
            try { videoExtractor.release() } catch (_: Exception) {}
            try { audioExtractor.release() } catch (_: Exception) {}
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun copyMuxTrack(
        extractor: MediaExtractor,
        format: MediaFormat,
        muxer: Mp4Muxer,
        dstTrackIndex: Int
    ) {
        val maxInput = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else 0
        val bufferSize = maxOf(maxInput, 512 * 1024).coerceIn(256 * 1024, 16 * 1024 * 1024)
        val buffer = ByteBuffer.allocate(bufferSize)
        while (true) {
            currentCoroutineContext().ensureActive()
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break
            val pts = extractor.sampleTime.coerceAtLeast(0L)
            val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                C.BUFFER_FLAG_KEY_FRAME
            } else {
                0
            }
            buffer.position(0)
            buffer.limit(sampleSize)
            muxer.writeSampleData(dstTrackIndex, buffer, BufferInfo(pts, sampleSize, flags))
            extractor.advance()
        }
    }


    private fun validateMedia(uri: Uri, format: DownloadFormat, audioOnly: Boolean): String {
        val extractor = MediaExtractor()
        try {
            contentResolver.openFileDescriptor(uri, "r").use { descriptor ->
                if (descriptor == null) throw IOException("File download tidak dapat diperiksa.")
                extractor.setDataSource(descriptor.fileDescriptor)
                var hasAudio = false
                var hasVideo = false
                var dimensions: String? = null
                val audioMimes = mutableSetOf<String>()
                for (index in 0 until extractor.trackCount) {
                    val track = extractor.getTrackFormat(index)
                    val mime = track.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/")) {
                        hasAudio = true
                        audioMimes.add(mime)
                    }
                    if (mime.startsWith("video/")) {
                        hasVideo = true
                        if (track.containsKey(MediaFormat.KEY_WIDTH) && track.containsKey(MediaFormat.KEY_HEIGHT)) {
                            dimensions = "${track.getInteger(MediaFormat.KEY_WIDTH)} × ${track.getInteger(MediaFormat.KEY_HEIGHT)}"
                        }
                    }
                    if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                        extractor.selectTrack(index)
                        try {
                            extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            val maxInput = if (track.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                                track.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                            } else 0
                            val sampleSize = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                extractor.sampleSize.toInt()
                            } else -1
                            val bufferCapacity = maxOf(maxInput, sampleSize, 64 * 1024).coerceIn(64 * 1024, 32 * 1024 * 1024)
                            val buffer = ByteBuffer.allocate(bufferCapacity)
                            val read = extractor.readSampleData(buffer, 0)
                            if (read <= 0 && extractor.sampleTrackIndex < 0) {
                                throw IOException("Sampel media kosong, rusak, atau trek tidak valid.")
                            }
                        } finally {
                            extractor.unselectTrack(index)
                        }
                    }
                }
                if (!hasAudio && !hasVideo) throw IOException("Respons tidak berisi track audio/video yang valid.")
                if (format.extension == "mp3" && audioMimes != setOf("audio/mpeg")) {
                    throw IOException("Isi audio bukan MP3 meskipun memiliki metadata ID3; file tidak disimpan dengan ekstensi yang salah.")
                }
                if (format.mimeType.startsWith("audio/") && hasVideo) {
                    throw IOException("Container audio ternyata berisi video; respons sumber tidak sesuai.")
                }
                if (audioOnly && (!hasAudio || hasVideo)) {
                    throw IOException("Sumber tidak menyediakan audio terpisah. Video tidak akan diganti ekstensi menjadi audio.")
                }
                if (!audioOnly && format.mimeType.startsWith("video/") && !hasVideo) {
                    throw IOException("Sumber hanya berisi audio. Gunakan tombol audio agar format disimpan dengan benar.")
                }
                return if (hasVideo) {
                    "Resolusi aktual: ${dimensions ?: "tidak tersedia"}"
                } else {
                    "Audio asli terverifikasi; tanpa konversi MP3."
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Format media tidak valid atau tidak didukung perangkat ini.", e)
        } finally {
            extractor.release()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun applySquashAndStretch(view: View, onClick: () -> Unit) {
        view.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    v.animate()
                        .scaleX(0.93f)
                        .scaleY(0.93f)
                        .translationY(6f)
                        .setDuration(70)
                        .start()
                }
                MotionEvent.ACTION_UP -> {
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .translationY(0f)
                        .setInterpolator(OvershootInterpolator(3.0f))
                        .setDuration(200)
                        .withEndAction {
                            if (v.isEnabled) onClick()
                        }
                        .start()
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .translationY(0f)
                        .setDuration(100)
                        .start()
                }
            }
            true
        }
    }

    private fun showImpactBanner(item: SavedMedia) {
        lastSavedMedia = item
        runOnUiThread {
            bannerTitleTextView.text = "FILE BERHASIL DISIMPAN!"
            bannerDescTextView.text = item.location
            playMediaButton.text = if (item.format.lowercase() in listOf("mp3", "m4a", "aac")) {
                "▶ PUTAR AUDIO SEKARANG"
            } else {
                "▶ PUTAR VIDEO SEKARANG"
            }

            impactBanner.visibility = View.VISIBLE
            impactBanner.translationY = -600f
            impactBanner.alpha = 0f

            impactBanner.animate()
                .translationY(0f)
                .alpha(1f)
                .setInterpolator(OvershootInterpolator(2.2f))
                .setDuration(450)
                .withEndAction {
                    triggerScreenShake()
                    triggerHapticImpact()
                }
                .start()

            impactBanner.removeCallbacks(dismissBannerRunnable)
            impactBanner.postDelayed(dismissBannerRunnable, 7000)
        }
    }

    private fun dismissBanner() {
        runOnUiThread {
            impactBanner.animate()
                .translationY(-600f)
                .alpha(0f)
                .setDuration(250)
                .withEndAction { impactBanner.visibility = View.GONE }
                .start()
        }
    }

    private fun triggerScreenShake() {
        val shake = 14f
        mainScrollView.animate()
            .translationY(shake)
            .setDuration(45)
            .withEndAction {
                mainScrollView.animate()
                    .translationY(-shake * 0.6f)
                    .setDuration(40)
                    .withEndAction {
                        mainScrollView.animate()
                            .translationY(0f)
                            .setDuration(35)
                            .start()
                    }
                    .start()
            }
            .start()
    }

    private fun triggerHapticImpact() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                @Suppress("DEPRECATION")
                vibrator?.vibrate(70)
            }
        } catch (_: Exception) {}
    }

    private fun openMedia(item: SavedMedia) {
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            val ext = item.format.lowercase()
            val mimeType = when (ext) {
                "mp4", "mkv", "webm", "mov" -> "video/*"
                "mp3", "m4a", "aac", "wav", "flac" -> "audio/*"
                "jpg", "jpeg", "png", "webp", "gif" -> "image/*"
                else -> "*/*"
            }
            val uri = item.uri ?: run {
                val file = File(item.location)
                if (file.exists()) {
                    FileProvider.getUriForFile(this, "${applicationContext.packageName}.fileprovider", file)
                } else {
                    Uri.parse(item.location)
                }
            }
            intent.setDataAndType(uri, mimeType)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(Intent.createChooser(intent, "Buka Media"))
        } catch (e: Exception) {
            Toast.makeText(this, "Tidak dapat membuka media: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}


