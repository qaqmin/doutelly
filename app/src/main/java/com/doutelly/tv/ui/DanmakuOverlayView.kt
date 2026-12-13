package com.doutelly.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.doutelly.tv.model.DouyinDanmaku
import kotlin.math.max

/**
 * Native BTelly-style lightweight 60fps scrolling danmaku overlay for Android TV.
 * Supports both VOD timeline-synced danmaku and Live real-time pushed danmaku.
 */
class DanmakuOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class ActiveItem(
        val text: String,
        val color: Int,
        var x: Float,
        val y: Float,
        val width: Float,
        val speedPxPerSec: Float,
        val lane: Int
    )

    var danmakuEnabled: Boolean = true
        set(value) {
            field = value
            if (!value) {
                activeItems.clear()
                invalidate()
            } else {
                postInvalidateOnAnimation()
            }
        }

    var halfScreenOnly: Boolean = true
        set(value) {
            field = value
            recomputeLanes()
        }

    private var isPlaying: Boolean = false
    private var lastFrameNano: Long = 0L
    private var timeline: List<DouyinDanmaku> = emptyList()
    private var nextCursor: Int = 0
    private var lastPosMs: Long = 0L

    private val activeItems = mutableListOf<ActiveItem>()
    private var laneCount = 7
    private var laneHeightPx = 46f

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f * resources.displayMetrics.scaledDensity / 1.5f
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        style = Paint.Style.FILL
        alpha = 230
    }

    private val strokePaint = Paint(fillPaint).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        alpha = 210
    }

    init {
        isFocusable = false
        isClickable = false
        val sp22 = 22f * resources.displayMetrics.scaledDensity
        fillPaint.textSize = sp22
        strokePaint.textSize = sp22
        laneHeightPx = sp22 * 1.48f
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeLanes()
    }

    private fun recomputeLanes() {
        val ratio = if (halfScreenOnly) 0.44f else 0.78f
        val usableH = max(height * ratio, laneHeightPx * 3f)
        laneCount = max(3, (usableH / laneHeightPx).toInt())
    }

    fun setDanmakuList(items: List<DouyinDanmaku>) {
        timeline = items.sortedBy { it.offsetMs }
        activeItems.clear()
        nextCursor = 0
        lastPosMs = 0L
        lastFrameNano = System.nanoTime()
        if (danmakuEnabled && timeline.isNotEmpty()) {
            postInvalidateOnAnimation()
        }
    }

    fun pushLiveDanmaku(text: String, color: Int = Color.WHITE) {
        if (!danmakuEnabled || text.isBlank() || width <= 0) return
        val wasEmpty = activeItems.isEmpty()
        isPlaying = true
        if (wasEmpty || lastFrameNano == 0L) {
            lastFrameNano = System.nanoTime()
        }
        spawnDanmaku(DouyinDanmaku(id = "${System.nanoTime()}", text = text, offsetMs = 0L, color = color))
    }

    fun setLivePlaying(playing: Boolean) {
        val wasPlaying = isPlaying
        isPlaying = playing
        if (playing && !wasPlaying && activeItems.isNotEmpty()) {
            lastFrameNano = System.nanoTime()
            postInvalidateOnAnimation()
        }
    }

    fun clear() {
        timeline = emptyList()
        activeItems.clear()
        nextCursor = 0
        invalidate()
    }

    fun onSeek(targetMs: Long) {
        activeItems.clear()
        lastPosMs = targetMs
        var idx = 0
        while (idx < timeline.size && timeline[idx].offsetMs < targetMs - 400L) {
            idx++
        }
        nextCursor = idx
        lastFrameNano = System.nanoTime()
        invalidate()
    }

    fun syncPosition(posMs: Long, playing: Boolean) {
        if (!danmakuEnabled) return
        val wasPlaying = isPlaying
        isPlaying = playing

        if (posMs + 1500L < lastPosMs || posMs - lastPosMs > 5000L) {
            onSeek(posMs)
        }
        lastPosMs = posMs

        if (playing && width > 0 && timeline.isNotEmpty()) {
            var spawned = 0
            while (nextCursor < timeline.size && timeline[nextCursor].offsetMs <= posMs + 250L) {
                val dm = timeline[nextCursor]
                nextCursor++
                if (posMs - dm.offsetMs <= 2500L && spawned < 4) {
                    spawnDanmaku(dm)
                    spawned++
                }
            }
        }
        if (playing && !wasPlaying) {
            lastFrameNano = System.nanoTime()
            postInvalidateOnAnimation()
        }
    }

    private fun spawnDanmaku(dm: DouyinDanmaku) {
        if (activeItems.size >= 45 || width <= 0) return
        val textW = fillPaint.measureText(dm.text)
        val durationSec = 7.5f + (textW / max(width.toFloat(), 1f)) * 2.2f
        val speed = (width + textW) / durationSec
        val startX = width.toFloat() + 16f

        val topMargin = 54f
        var chosenLane = -1
        for (lane in 0 until laneCount) {
            val laneRightmost = activeItems
                .filter { it.lane == lane }
                .maxOfOrNull { it.x + it.width }
            if (laneRightmost == null || laneRightmost < width - 48f) {
                chosenLane = lane
                break
            }
        }
        if (chosenLane < 0) return

        val y = topMargin + (chosenLane + 1) * laneHeightPx
        activeItems.add(
            ActiveItem(
                text = dm.text,
                color = dm.color,
                x = startX,
                y = y,
                width = textW,
                speedPxPerSec = speed,
                lane = chosenLane
            )
        )
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!danmakuEnabled || activeItems.isEmpty()) return

        val now = System.nanoTime()
        val dtSec = if (lastFrameNano == 0L || !isPlaying) {
            0f
        } else {
            ((now - lastFrameNano) / 1_000_000_000f).coerceIn(0f, 0.1f)
        }
        lastFrameNano = now

        val iter = activeItems.iterator()
        while (iter.hasNext()) {
            val item = iter.next()
            item.x -= item.speedPxPerSec * dtSec
            if (item.x + item.width < -32f) {
                iter.remove()
                continue
            }
            fillPaint.color = item.color
            fillPaint.alpha = 230
            canvas.drawText(item.text, item.x, item.y, strokePaint)
            canvas.drawText(item.text, item.x, item.y, fillPaint)
        }

        if (isPlaying && activeItems.isNotEmpty()) {
            postInvalidateOnAnimation()
        }
    }
}
