package com.example.downloader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

class CapCutTimelineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var editor: VideoTimelineEditor? = null
        set(value) {
            field = value
            requestLayout()
            invalidate()
        }

    var playheadMs: Long = 0L
        set(value) {
            field = value.coerceIn(0L, editor?.durationMs ?: 0L)
            invalidate()
        }

    var zoomFactor: Float = 1f
        set(value) {
            field = value.coerceIn(1f, 8f)
            requestLayout()
            invalidate()
        }

    var onScrub: ((ms: Long, fromUser: Boolean) -> Unit)? = null
    var onClipTapped: ((clipIndex: Int) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val rulerHeight = 24f * density
    private val horizontalPad = 14f * density
    private val thumbs = mutableListOf<Bitmap>()
    private var thumbJob: Job? = null
    private var scope: CoroutineScope? = null

    private val rulerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B0ACA3")
        textSize = 10f * density
        strokeWidth = 1.5f * density
    }
    private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#181822")
    }
    private val keptBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.parseColor("#E8E3D9")
    }
    private val selectedBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        color = Color.parseColor("#C6FF3D")
    }
    private val deletedOverlayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C809090D")
    }
    private val deletedStripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF554D")
        strokeWidth = 2f * density
    }
    private val splitDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#111111")
        strokeWidth = 3f * density
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 2.5f * density
    }
    private val playheadHeadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C6FF3D")
    }

    private var downX = 0f
    private var isDragging = false

    fun loadThumbnails(videoFile: File, durationMs: Long, count: Int = 10) {
        clearThumbs()
        scope?.cancel()
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = newScope
        thumbJob = newScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val list = mutableListOf<Bitmap>()
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(videoFile.absolutePath)
                    val safeCount = count.coerceIn(4, 16)
                    for (i in 0 until safeCount) {
                        if (!isActive) break
                        val timeUs = (durationMs * 1000L * (i * 2 + 1)) / (safeCount * 2L)
                        val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        if (frame != null) {
                            val scaled = Bitmap.createScaledBitmap(frame, 140, 140, true)
                            if (scaled !== frame) frame.recycle()
                            list.add(scaled)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { retriever.release() }
                }
                list
            }
            if (isActive) {
                thumbs.addAll(loaded)
                invalidate()
            } else {
                loaded.forEach { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    private fun clearThumbs() {
        thumbJob?.cancel()
        thumbs.forEach { if (!it.isRecycled) it.recycle() }
        thumbs.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        scope?.cancel()
        clearThumbs()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val parentWidth = (parent as? View)?.width?.takeIf { it > 0 }
            ?: MeasureSpec.getSize(widthMeasureSpec)
        val desiredWidth = ((parentWidth * zoomFactor).toInt()).coerceAtLeast(parentWidth)
        val desiredHeight = (104f * density).toInt()
        setMeasuredDimension(desiredWidth, resolveSize(desiredHeight, heightMeasureSpec))
    }

    private fun trackRect(): RectF = RectF(
        horizontalPad,
        rulerHeight + 4f * density,
        width - horizontalPad,
        height - 6f * density
    )

    private fun msToX(ms: Long, track: RectF, durationMs: Long): Float {
        if (durationMs <= 0L) return track.left
        val fraction = (ms.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        return track.left + fraction * track.width()
    }

    private fun xToMs(x: Float, track: RectF, durationMs: Long): Long {
        if (track.width() <= 0f || durationMs <= 0L) return 0L
        val fraction = ((x - track.left) / track.width()).coerceIn(0f, 1f)
        return (fraction * durationMs).toLong()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ed = editor ?: return
        val durationMs = ed.durationMs
        val track = trackRect()

        // 1. Time Ruler
        val tickCount = (4 * zoomFactor).toInt().coerceIn(4, 16)
        for (i in 0..tickCount) {
            val ms = (durationMs * i) / tickCount
            val x = msToX(ms, track, durationMs)
            canvas.drawLine(x, rulerHeight - 6f * density, x, rulerHeight, rulerPaint)
            val label = VideoTrimHelper.formatTimestamp(ms, includeTenths = false)
            val tw = rulerPaint.measureText(label)
            val tx = (x - tw / 2f).coerceIn(2f * density, width - tw - 2f * density)
            canvas.drawText(label, tx, rulerHeight - 9f * density, rulerPaint)
        }

        // 2. Filmstrip background & thumbnails
        canvas.drawRect(track, trackBgPaint)
        if (thumbs.isNotEmpty()) {
            val cellWidth = track.width() / thumbs.size
            val srcRect = Rect()
            val dstRect = RectF()
            thumbs.forEachIndexed { idx, bmp ->
                if (!bmp.isRecycled) {
                    srcRect.set(0, 0, bmp.width, bmp.height)
                    dstRect.set(
                        track.left + idx * cellWidth,
                        track.top,
                        track.left + (idx + 1) * cellWidth,
                        track.bottom
                    )
                    canvas.drawBitmap(bmp, srcRect, dstRect, null)
                }
            }
        }

        // 3. Clip overlays, split dividers, deleted hatches, and selected highlight
        val clips = ed.clips()
        val selectedIdx = ed.selectedClipIndex
        clips.forEachIndexed { index, clip ->
            val left = msToX(clip.startMs, track, durationMs)
            val right = msToX(clip.endMs, track, durationMs)
            val rect = RectF(left, track.top, right, track.bottom)
            if (clip.deleted) {
                canvas.drawRect(rect, deletedOverlayPaint)
                canvas.save()
                canvas.clipRect(rect)
                val step = 12f * density
                var sx = left - track.height()
                while (sx < right) {
                    canvas.drawLine(sx, track.bottom, sx + track.height(), track.top, deletedStripePaint)
                    sx += step
                }
                canvas.restore()
            }
            if (index > 0) {
                canvas.drawLine(left, track.top, left, track.bottom, splitDividerPaint)
            }
            canvas.drawRect(rect, if (index == selectedIdx) selectedBorderPaint else keptBorderPaint)
        }

        // 4. Playhead needle + top handle
        val px = msToX(playheadMs, track, durationMs)
        canvas.drawLine(px, rulerHeight - 2f * density, px, height.toFloat(), playheadPaint)
        val half = 7f * density
        val head = Path().apply {
            moveTo(px - half, rulerHeight - 10f * density)
            lineTo(px + half, rulerHeight - 10f * density)
            lineTo(px, rulerHeight + 1f * density)
            close()
        }
        canvas.drawPath(head, playheadHeadPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val ed = editor ?: return false
        val track = trackRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging && abs(event.x - downX) > 6f * density) {
                    isDragging = true
                }
                val targetMs = xToMs(event.x, track, ed.durationMs)
                playheadMs = targetMs
                onScrub?.invoke(targetMs, true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val targetMs = xToMs(event.x, track, ed.durationMs)
                playheadMs = targetMs
                onScrub?.invoke(targetMs, true)
                if (!isDragging) {
                    val idx = ed.selectClipAt(targetMs)
                    onClipTapped?.invoke(idx)
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
