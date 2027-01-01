package com.doutelly.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DecoderWatchdogTest {

    @Test
    fun classifyPlaybackError_distinguishesNetworkVsDecoder() {
        assertEquals(
            PlaybackErrorKind.NETWORK_OR_SOURCE,
            DecoderWatchdog.classifyPlaybackError(2004, "ERROR_CODE_IO_BAD_HTTP_STATUS", "403 Forbidden")
        )
        assertEquals(
            PlaybackErrorKind.DECODER_OR_RENDERER,
            DecoderWatchdog.classifyPlaybackError(4003, "ERROR_CODE_DECODING_FAILED", "MediaCodecVideoRenderer error")
        )
        assertEquals(
            PlaybackErrorKind.DECODER_OR_RENDERER,
            DecoderWatchdog.classifyPlaybackError(1000, "UNKNOWN", "OMX.allwinner.video.decoder.hevc cedarc crash")
        )
    }

    @Test
    fun networkErrorNeverTrapsSessionInSoftwareDecoder() {
        val state = DecoderWatchdogState(allwinnerDetected = true)
        assertFalse(state.effectiveUseSoftwareDecoder())

        // First URL fails with 403 -> try next URL
        assertEquals(
            WatchdogRecoveryAction.TRY_NEXT_URL,
            state.onPlaybackError(PlaybackErrorKind.NETWORK_OR_SOURCE, hasMoreUrls = true)
        )
        // Last URL also fails with 403 -> fail visibly, do NOT flip to software decoder!
        assertEquals(
            WatchdogRecoveryAction.FAIL_VISIBLE,
            state.onPlaybackError(PlaybackErrorKind.NETWORK_OR_SOURCE, hasMoreUrls = false)
        )
        assertFalse(state.effectiveUseSoftwareDecoder())
    }

    @Test
    fun decoderErrorTriggersTempSwFallbackAndRestoresHwOnNextVideo() {
        val state = DecoderWatchdogState(allwinnerDetected = false)
        assertEquals(
            WatchdogRecoveryAction.TEMP_FALLBACK_TO_SW,
            state.onPlaybackError(PlaybackErrorKind.DECODER_OR_RENDERER, hasMoreUrls = false)
        )
        assertTrue(state.effectiveUseSoftwareDecoder())
        assertTrue(state.tempSoftwareFallbackActive)
        assertEquals(1, state.totalAutoFallbacks)

        // Switching to next video restores HW decoding
        assertTrue(state.onNewMediaItem())
        assertFalse(state.effectiveUseSoftwareDecoder())
        assertFalse(state.tempSoftwareFallbackActive)
    }

    @Test
    fun manualSoftwareModeStaysEnabledAcrossMediaItems() {
        val state = DecoderWatchdogState()
        state.setManualSoftwareDecoder(true)
        assertTrue(state.effectiveUseSoftwareDecoder())
        assertFalse(state.onNewMediaItem())
        assertTrue(state.effectiveUseSoftwareDecoder())
    }

    @Test
    fun droppedFrameStormTriggersFallbackFasterOnAllwinner() {
        val aw = DecoderWatchdogState(allwinnerDetected = true)
        assertFalse(aw.onDroppedFrames(20))
        assertTrue(aw.onDroppedFrames(15))
        assertTrue(aw.tempSoftwareFallbackActive)
    }

    @Test
    fun allwinnerDeviceDetectionMatchesCommonBoards() {
        assertTrue(DecoderWatchdog.isAllwinnerDevice("sun50iw9p1", "apollo", "Allwinner", "H618-TV"))
        assertFalse(DecoderWatchdog.isAllwinnerDevice("qcom", "kalama", "Xiaomi", "Pad 6"))
    }
}
