package com.doutelly.tv.player

import androidx.media3.common.PlaybackException

enum class PlaybackErrorKind {
    DECODER_OR_RENDERER,
    NETWORK_OR_SOURCE,
    OTHER
}

enum class WatchdogRecoveryAction {
    TRY_NEXT_URL,
    TEMP_FALLBACK_TO_SW,
    FAIL_VISIBLE
}

object DecoderWatchdog {

    private val ALLWINNER_TOKENS = listOf(
        "allwinner", "sun50i", "sun55i", "sun8i", "h618", "h616", "h700", "h713", "cedarc", "petrel", "cupid", "apollo"
    )

    fun isAllwinnerDevice(
        hardware: String,
        board: String,
        manufacturer: String,
        model: String,
        socModel: String = ""
    ): Boolean {
        val combined = "$hardware $board $manufacturer $model $socModel".lowercase()
        return ALLWINNER_TOKENS.any { combined.contains(it) }
    }

    fun classifyPlaybackError(
        errorCode: Int,
        errorCodeName: String = "",
        message: String? = null
    ): PlaybackErrorKind {
        // Media3 decoder / video frame / audio sink codes live in 4000..5999
        if (errorCode in 4000..4999) {
            return PlaybackErrorKind.DECODER_OR_RENDERER
        }
        // Media3 IO / HTTP / parsing / manifest codes live in 2000..3999
        if (errorCode in 2000..3999) {
            return PlaybackErrorKind.NETWORK_OR_SOURCE
        }
        val nameUpper = errorCodeName.uppercase()
        if (nameUpper.contains("DECODER") || nameUpper.contains("DECODING") || nameUpper.contains("VIDEO_FRAME")) {
            return PlaybackErrorKind.DECODER_OR_RENDERER
        }
        if (nameUpper.contains("IO_") || nameUpper.contains("HTTP") || nameUpper.contains("TIMEOUT") || nameUpper.contains("PARSING")) {
            return PlaybackErrorKind.NETWORK_OR_SOURCE
        }
        val msgLower = message.orEmpty().lowercase()
        if (msgLower.contains("mediacodec") || msgLower.contains("codec") || msgLower.contains("decoder") || msgLower.contains("cedarc")) {
            return PlaybackErrorKind.DECODER_OR_RENDERER
        }
        if (msgLower.contains("403") || msgLower.contains("404") || msgLower.contains("timeout") || msgLower.contains("unable to connect")) {
            return PlaybackErrorKind.NETWORK_OR_SOURCE
        }
        return PlaybackErrorKind.OTHER
    }

    fun classifyException(error: PlaybackException): PlaybackErrorKind {
        return classifyPlaybackError(error.errorCode, error.errorCodeName, error.message)
    }
}

/**
 * Per-item decoder health & recovery state machine.
 * Prevents transient 403/network failures from permanently trapping the whole session in software decoding,
 * while allowing instant per-video software recovery on HW codec failures or severe dropped-frame storms.
 */
class DecoderWatchdogState(
    val allwinnerDetected: Boolean = false,
    private val droppedFrameThreshold: Int = if (allwinnerDetected) 32 else 48
) {
    var manualSoftwareDecoder: Boolean = false
        private set

    var tempSoftwareFallbackActive: Boolean = false
        private set

    var consecutiveDroppedFrames: Int = 0
        private set

    var totalAutoFallbacks: Int = 0
        private set

    fun effectiveUseSoftwareDecoder(): Boolean = manualSoftwareDecoder || tempSoftwareFallbackActive

    fun setManualSoftwareDecoder(enabled: Boolean) {
        manualSoftwareDecoder = enabled
        tempSoftwareFallbackActive = false
        consecutiveDroppedFrames = 0
    }

    /**
     * Call when switching to a new video or live room.
     * Returns true if the player should revert from temporary software fallback back to hardware decoding.
     */
    fun onNewMediaItem(): Boolean {
        consecutiveDroppedFrames = 0
        if (tempSoftwareFallbackActive && !manualSoftwareDecoder) {
            tempSoftwareFallbackActive = false
            return true
        }
        return false
    }

    fun onPlaybackError(kind: PlaybackErrorKind, hasMoreUrls: Boolean): WatchdogRecoveryAction {
        if (hasMoreUrls) {
            return WatchdogRecoveryAction.TRY_NEXT_URL
        }
        if (kind == PlaybackErrorKind.DECODER_OR_RENDERER && !effectiveUseSoftwareDecoder()) {
            tempSoftwareFallbackActive = true
            totalAutoFallbacks++
            consecutiveDroppedFrames = 0
            return WatchdogRecoveryAction.TEMP_FALLBACK_TO_SW
        }
        return WatchdogRecoveryAction.FAIL_VISIBLE
    }

    /**
     * Call on Media3 AnalyticsListener.onDroppedVideoFrames.
     * Returns true when dropped frames exceed threshold on HW decode and SW fallback is triggered.
     */
    fun onDroppedFrames(droppedCount: Int): Boolean {
        if (effectiveUseSoftwareDecoder() || droppedCount <= 0) return false
        consecutiveDroppedFrames += droppedCount
        if (consecutiveDroppedFrames >= droppedFrameThreshold) {
            tempSoftwareFallbackActive = true
            totalAutoFallbacks++
            consecutiveDroppedFrames = 0
            return true
        }
        return false
    }

    fun onHealthyPlaybackTick() {
        if (consecutiveDroppedFrames > 0) {
            consecutiveDroppedFrames = (consecutiveDroppedFrames - 4).coerceAtLeast(0)
        }
    }

    /**
     * Call on Media3 AnalyticsListener.onVideoCodecError.
     */
    fun onVideoCodecError(): Boolean {
        if (effectiveUseSoftwareDecoder()) return false
        tempSoftwareFallbackActive = true
        totalAutoFallbacks++
        consecutiveDroppedFrames = 0
        return true
    }
}
