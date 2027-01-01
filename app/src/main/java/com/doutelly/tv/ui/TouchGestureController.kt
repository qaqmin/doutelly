package com.doutelly.tv.ui

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Full touch & tablet gesture controller that coexists seamlessly with Android TV D-Pad navigation:
 * - Single tap: toggle HUD / quick action bar
 * - Double tap: play / pause
 * - Long press hold: 2.0x speed boost until finger released
 * - Center vertical fling: next / previous video or live room
 * - Left-edge vertical drag: brightness control
 * - Right-edge vertical drag: media volume control
 * - Horizontal drag: interactive seek (±seconds)
 */
class TouchGestureController(
    private val activity: Activity,
    private val targetView: View,
    private val isBlocked: () -> Boolean,
    private val onSingleTap: () -> Unit,
    private val onDoubleTap: () -> Unit,
    private val onSwipeNext: () -> Unit,
    private val onSwipePrevious: () -> Unit,
    private val onLongPressBoostChanged: (Boolean) -> Unit,
    private val onSeekPreview: (deltaMs: Long, commit: Boolean) -> Unit,
    private val onHudMessage: (String) -> Unit
) {
    private enum class DragMode { NONE, BRIGHTNESS, VOLUME, SEEK }

    private val audioManager = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var dragMode = DragMode.NONE
    private var isBoostHolding = false
    private var downX = 0f
    private var downY = 0f
    private var startBrightness = 0.5f
    private var startVolume = 0
    private var maxVolume = 15
    private var pendingSeekDeltaMs = 0L

    private val gestureDetector = GestureDetector(
        activity,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (!isBlocked()) onSingleTap()
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!isBlocked()) onDoubleTap()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (isBlocked() || dragMode != DragMode.NONE) return
                isBoostHolding = true
                onLongPressBoostChanged(true)
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (isBlocked() || e1 == null || dragMode != DragMode.NONE) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                val w = targetView.width.coerceAtLeast(1)
                val inCenterColumn = e1.x in (w * 0.2f)..(w * 0.8f)
                if (inCenterColumn && abs(dy) > abs(dx) * 1.4f && abs(dy) > 90f && abs(velocityY) > 250f) {
                    if (dy < 0) onSwipeNext() else onSwipePrevious()
                    return true
                }
                return false
            }
        }
    )

    fun attach() {
        targetView.setOnTouchListener { _, event ->
            if (isBlocked()) return@setOnTouchListener false
            gestureDetector.onTouchEvent(event)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragMode = DragMode.NONE
                    downX = event.x
                    downY = event.y
                    pendingSeekDeltaMs = 0L
                    val lp = activity.window.attributes
                    startBrightness = if (lp.screenBrightness in 0.01f..1f) lp.screenBrightness else 0.5f
                    maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    startVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isBoostHolding) return@setOnTouchListener true
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val w = targetView.width.coerceAtLeast(1).toFloat()
                    val h = targetView.height.coerceAtLeast(1).toFloat()

                    if (dragMode == DragMode.NONE && (abs(dx) > 36f || abs(dy) > 36f)) {
                        if (abs(dx) > abs(dy) * 1.3f) {
                            dragMode = DragMode.SEEK
                        } else if (downX < w * 0.2f) {
                            dragMode = DragMode.BRIGHTNESS
                        } else if (downX > w * 0.8f) {
                            dragMode = DragMode.VOLUME
                        }
                    }

                    when (dragMode) {
                        DragMode.BRIGHTNESS -> {
                            val delta = (-dy) / (h * 0.65f)
                            val target = (startBrightness + delta).coerceIn(0.05f, 1.0f)
                            val lp = activity.window.attributes
                            lp.screenBrightness = target
                            activity.window.attributes = lp
                            onHudMessage("☀️ 亮度 ${(target * 100).toInt()}%")
                        }
                        DragMode.VOLUME -> {
                            val deltaVol = ((-dy) / (h * 0.65f) * maxVolume).toInt()
                            val targetVol = (startVolume + deltaVol).coerceIn(0, maxVolume)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                            val pct = (targetVol * 100) / maxVolume
                            onHudMessage("🔊 音量 $pct%")
                        }
                        DragMode.SEEK -> {
                            val seconds = ((dx / w) * 90f).toLong()
                            pendingSeekDeltaMs = seconds * 1000L
                            onSeekPreview(pendingSeekDeltaMs, false)
                        }
                        DragMode.NONE -> {}
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isBoostHolding) {
                        isBoostHolding = false
                        onLongPressBoostChanged(false)
                    }
                    if (dragMode == DragMode.SEEK && abs(pendingSeekDeltaMs) >= 1000L) {
                        onSeekPreview(pendingSeekDeltaMs, true)
                    }
                    dragMode = DragMode.NONE
                    pendingSeekDeltaMs = 0L
                }
            }
            true
        }
    }
}
