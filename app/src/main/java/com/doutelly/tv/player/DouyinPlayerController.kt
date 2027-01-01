package com.doutelly.tv.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.doutelly.tv.engine.DouyinWebEngine
import com.doutelly.tv.model.DouyinLiveRoom
import com.doutelly.tv.model.DouyinVideo
import com.doutelly.tv.model.LiveStreamLine
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class DouyinPlayerController(
    private val context: Context,
    private val playerView: PlayerView,
    private val lowRamMode: Boolean = false,
    private val onVideoEnded: () -> Unit,
    private val onStateChanged: (status: String, decoderInfo: String) -> Unit,
    private val onDecoderNotice: (String) -> Unit = {}
) {
    companion object {
        private const val TAG = "DouyinPlayer"
        private const val PREFETCH_BYTES = 1_500_000L
        private const val MAX_CACHE_BYTES_NORMAL = 80L * 1024L * 1024L
        private const val MAX_CACHE_BYTES_LOW_RAM = 24L * 1024L * 1024L
        val SPEED_STEPS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    }

    private val isAllwinner: Boolean = DecoderWatchdog.isAllwinnerDevice(
        hardware = Build.HARDWARE.orEmpty(),
        board = Build.BOARD.orEmpty(),
        manufacturer = Build.MANUFACTURER.orEmpty(),
        model = Build.MODEL.orEmpty(),
        socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
    )

    private val watchdog = DecoderWatchdogState(allwinnerDetected = isAllwinner)

    private var player: ExoPlayer? = null
    private var currentVideo: DouyinVideo? = null
    private var currentLive: DouyinLiveRoom? = null
    private var isLiveMode: Boolean = false
    private var currentUrls: List<String> = emptyList()
    private var currentLiveLines: List<LiveStreamLine> = emptyList()
    private var currentUrlIndex: Int = 0

    var useSoftwareDecoder: Boolean
        get() = watchdog.effectiveUseSoftwareDecoder()
        private set(_) {}

    val isManualSoftwareDecoder: Boolean
        get() = watchdog.manualSoftwareDecoder

    var prefer1080p: Boolean = false
        private set
    var autoNext: Boolean = true
    var activeDecoderName: String = "硬解"
        private set

    var playbackSpeed: Float = 1.0f
        private set
    private var speedBeforeBoost: Float = 1.0f
    var isTempSpeedBoostActive: Boolean = false
        private set

    private val prefetchExecutor = Executors.newSingleThreadExecutor()
    @Volatile
    private var activeCacheWriter: CacheWriter? = null
    @Volatile
    private var lastPrefetchedUrl: String = ""

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private val simpleCache: SimpleCache by lazy {
        val dir = File(context.cacheDir, "douyin_media_cache")
        val maxBytes = if (lowRamMode) MAX_CACHE_BYTES_LOW_RAM else MAX_CACHE_BYTES_NORMAL
        SimpleCache(
            dir,
            LeastRecentlyUsedCacheEvictor(maxBytes),
            StandaloneDatabaseProvider(context)
        )
    }

    private val vodUpstreamFactory: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent(DouyinWebEngine.DESKTOP_UA)
            .setDefaultRequestProperties(mapOf("Referer" to "https://www.douyin.com/"))
    }

    private val liveUpstreamFactory: OkHttpDataSource.Factory by lazy {
        OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent(DouyinWebEngine.DESKTOP_UA)
            .setDefaultRequestProperties(mapOf("Referer" to "https://live.douyin.com/"))
    }

    private val cacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(vodUpstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun init(preferSoftware: Boolean = false) {
        watchdog.setManualSoftwareDecoder(preferSoftware)
        rebuildPlayer(useSw = watchdog.effectiveUseSoftwareDecoder())
    }

    private fun rebuildPlayer(useSw: Boolean) {
        releasePlayerOnly()

        val renderersFactory = DefaultRenderersFactory(context).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            if (useSw) {
                setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                    val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                        mimeType, requiresSecureDecoder, requiresTunnelingDecoder
                    )
                    if (mimeType.startsWith("video/")) {
                        val sw = all.filter {
                            it.name.startsWith("c2.android.") || it.name.startsWith("OMX.google.")
                        }
                        if (sw.isNotEmpty()) sw else all
                    } else {
                        all
                    }
                }
            }
        }

        val minBuf = if (lowRamMode) 6_000 else 10_000
        val maxBuf = if (lowRamMode) 16_000 else 30_000
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(minBuf, maxBuf, 400, 1_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exo = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheDataSourceFactory))
            .build()

        exo.repeatMode = if (autoNext) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        if (!isLiveMode && playbackSpeed != 1.0f) {
            exo.playbackParameters = PlaybackParameters(playbackSpeed)
        }
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> onStateChanged("缓冲中...", activeDecoderName)
                    Player.STATE_READY -> {
                        watchdog.onHealthyPlaybackTick()
                        onStateChanged(
                            if (exo.isPlaying) (if (isLiveMode) "直播中" else "播放中") else "已暂停",
                            activeDecoderName
                        )
                    }
                    Player.STATE_ENDED -> {
                        if (!isLiveMode && autoNext) onVideoEnded()
                    }
                    else -> {}
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (exo.playbackState == Player.STATE_READY) {
                    onStateChanged(
                        if (isPlaying) (if (isLiveMode) "直播中" else "播放中") else "已暂停",
                        activeDecoderName
                    )
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val q = if (isLiveMode) currentLiveLineLabel() else (if (prefer1080p) "1080P" else "720P")
                    val decTag = when {
                        watchdog.manualSoftwareDecoder -> "软解"
                        watchdog.tempSoftwareFallbackActive -> "软解(自动护航)"
                        else -> "硬解"
                    }
                    val tag = "${videoSize.width}×${videoSize.height} · $q · $decTag"
                    activeDecoderName = tag
                    onStateChanged(
                        if (exo.isPlaying) (if (isLiveMode) "直播中" else "播放中") else "就绪",
                        tag
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val kind = DecoderWatchdog.classifyException(error)
                Log.w(TAG, "Player error[$kind] on url[$currentUrlIndex/${currentUrls.size}]: ${error.errorCodeName} - ${error.message}")
                val hasMoreUrls = currentUrlIndex + 1 < currentUrls.size
                when (watchdog.onPlaybackError(kind, hasMoreUrls)) {
                    WatchdogRecoveryAction.TRY_NEXT_URL -> {
                        currentUrlIndex++
                        Log.i(TAG, "Trying fallback url[$currentUrlIndex]: ${currentUrls[currentUrlIndex].take(90)}")
                        if (isLiveMode) {
                            playLiveUrlInternal(currentUrls[currentUrlIndex])
                        } else {
                            playUrlInternal(currentUrls[currentUrlIndex])
                        }
                    }
                    WatchdogRecoveryAction.TEMP_FALLBACK_TO_SW -> {
                        Log.i(TAG, "Decoder error detected — temporary SW fallback for current item only")
                        onDecoderNotice("检测到硬解异常，本条已自动切软解护航（下条恢复硬解）")
                        val resumePos = if (!isLiveMode) exo.currentPosition.coerceAtLeast(0L) else 0L
                        rebuildPlayer(useSw = true)
                        replayCurrentAt(resumePos)
                    }
                    WatchdogRecoveryAction.FAIL_VISIBLE -> {
                        val hint = if (kind == PlaybackErrorKind.NETWORK_OR_SOURCE) {
                            "线路受限/失效 (${error.errorCodeName})"
                        } else {
                            "播放失败: ${error.errorCodeName}"
                        }
                        onStateChanged(hint, activeDecoderName)
                    }
                }
            }
        })

        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                Log.i(TAG, "Video decoder initialized: $decoderName (${initializationDurationMs}ms) allwinner=$isAllwinner")
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                Log.i(TAG, "Video format: ${format.width}x${format.height} @ ${format.frameRate}fps bitrate=${format.bitrate} codec=${format.codecs}")
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                if (watchdog.onDroppedFrames(droppedFrames)) {
                    Log.w(TAG, "Dropped-frame storm ($droppedFrames frames in ${elapsedMs}ms) -> auto SW fallback")
                    onDecoderNotice("检测到硬解严重掉帧，已自动切换软解护航")
                    val resumePos = if (!isLiveMode) exo.currentPosition.coerceAtLeast(0L) else 0L
                    playerView.post {
                        rebuildPlayer(useSw = true)
                        replayCurrentAt(resumePos)
                    }
                }
            }

            override fun onVideoCodecError(
                eventTime: AnalyticsListener.EventTime,
                videoCodecError: Exception
            ) {
                Log.w(TAG, "VideoCodecError: ${videoCodecError.message}")
                if (watchdog.onVideoCodecError()) {
                    onDecoderNotice("硬解码器报错，本条已自动切软解防绿屏")
                    val resumePos = if (!isLiveMode) exo.currentPosition.coerceAtLeast(0L) else 0L
                    playerView.post {
                        rebuildPlayer(useSw = true)
                        replayCurrentAt(resumePos)
                    }
                }
            }
        })

        player = exo
        playerView.player = exo
    }

    private fun replayCurrentAt(positionMs: Long) {
        if (isLiveMode) {
            currentUrls.getOrNull(currentUrlIndex)?.let { playLiveUrlInternal(it) }
                ?: currentLive?.let { playLiveRoom(it) }
        } else {
            val url = currentUrls.getOrNull(currentUrlIndex)
            if (url != null) {
                playUrlInternal(url, seekToMs = positionMs)
            } else {
                currentVideo?.let { playVideo(it) }
            }
        }
    }

    fun playVideo(video: DouyinVideo) {
        if (watchdog.onNewMediaItem()) {
            Log.i(TAG, "Restoring HW decoder for next video")
            rebuildPlayer(useSw = false)
        }
        isLiveMode = false
        currentLive = null
        currentLiveLines = emptyList()
        currentVideo = video
        currentUrls = video.buildPlayUrls(prefer1080p)
        currentUrlIndex = 0
        if (currentUrls.isEmpty()) {
            onStateChanged("无可用播放地址", activeDecoderName)
            return
        }
        playUrlInternal(currentUrls[0])
    }

    fun playLiveRoom(room: DouyinLiveRoom) {
        if (watchdog.onNewMediaItem()) {
            Log.i(TAG, "Restoring HW decoder for next live room")
            rebuildPlayer(useSw = false)
        }
        isLiveMode = true
        currentVideo = null
        currentLive = room
        try { activeCacheWriter?.cancel() } catch (_: Exception) {}
        currentLiveLines = room.buildStreamLines(prefer1080p)
        currentUrls = currentLiveLines.map { it.url }
        currentUrlIndex = 0
        if (currentUrls.isEmpty()) {
            onStateChanged("无可用直播流地址", activeDecoderName)
            return
        }
        playLiveUrlInternal(currentUrls[0])
    }

    fun switchLiveStreamLine(): String? {
        if (!isLiveMode || currentLiveLines.size <= 1) return null
        currentUrlIndex = (currentUrlIndex + 1) % currentLiveLines.size
        val line = currentLiveLines[currentUrlIndex]
        playLiveUrlInternal(line.url)
        return line.label
    }

    fun currentLiveLineLabel(): String =
        currentLiveLines.getOrNull(currentUrlIndex)?.label ?: "原画"

    fun prefetchVideo(video: DouyinVideo?) {
        if (lowRamMode || video == null || isLiveMode) return
        val url = video.buildPlayUrls(prefer1080p).firstOrNull() ?: return
        if (url == lastPrefetchedUrl) return
        lastPrefetchedUrl = url
        try { activeCacheWriter?.cancel() } catch (_: Exception) {}
        prefetchExecutor.execute {
            try {
                val ds = cacheDataSourceFactory.createDataSource()
                val spec = DataSpec.Builder()
                    .setUri(Uri.parse(url))
                    .setPosition(0)
                    .setLength(PREFETCH_BYTES)
                    .build()
                val writer = CacheWriter(ds, spec, null, null)
                activeCacheWriter = writer
                writer.cache()
                Log.i(TAG, "Prefetched 1.5MB for next video: ${video.awemeId}")
            } catch (e: Exception) {
                Log.d(TAG, "Prefetch skipped/cancelled: ${e.message}")
            }
        }
    }

    private fun playUrlInternal(url: String, seekToMs: Long = 0L) {
        val exo = player ?: return
        Log.i(TAG, "Playing URL: ${url.take(110)}")
        exo.repeatMode = if (autoNext) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        exo.playbackParameters = PlaybackParameters(playbackSpeed)
        exo.setMediaItem(MediaItem.fromUri(Uri.parse(url)))
        exo.prepare()
        if (seekToMs > 0L) exo.seekTo(seekToMs)
        exo.playWhenReady = true
    }

    private fun playLiveUrlInternal(url: String) {
        val exo = player ?: return
        Log.i(TAG, "Playing LIVE URL: ${url.take(120)}")
        exo.repeatMode = Player.REPEAT_MODE_OFF
        exo.playbackParameters = PlaybackParameters(1.0f)
        val item = MediaItem.fromUri(Uri.parse(url))
        val source = if (url.contains(".m3u8", ignoreCase = true)) {
            HlsMediaSource.Factory(liveUpstreamFactory).createMediaSource(item)
        } else {
            ProgressiveMediaSource.Factory(liveUpstreamFactory).createMediaSource(item)
        }
        exo.setMediaSource(source)
        exo.prepare()
        exo.playWhenReady = true
    }

    fun togglePlayPause(): Boolean {
        val exo = player ?: return false
        if (exo.isPlaying) {
            exo.pause()
            return false
        } else {
            exo.play()
            return true
        }
    }

    fun setPlaybackSpeed(speed: Float): Float {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        playbackSpeed = clamped
        if (!isLiveMode) {
            player?.playbackParameters = PlaybackParameters(clamped)
        }
        return clamped
    }

    fun cyclePlaybackSpeed(): Float {
        val idx = SPEED_STEPS.indexOfFirst { kotlin.math.abs(it - playbackSpeed) < 0.05f }
        val next = SPEED_STEPS[(idx + 1) % SPEED_STEPS.size]
        return setPlaybackSpeed(next)
    }

    fun setTempSpeedBoost(active: Boolean) {
        if (isLiveMode) return
        if (active && !isTempSpeedBoostActive) {
            speedBeforeBoost = playbackSpeed
            isTempSpeedBoostActive = true
            player?.playbackParameters = PlaybackParameters(2.0f)
        } else if (!active && isTempSpeedBoostActive) {
            isTempSpeedBoostActive = false
            player?.playbackParameters = PlaybackParameters(speedBeforeBoost)
        }
    }

    fun seekBy(deltaMs: Long): Pair<Long, Long> {
        if (isLiveMode) return 0L to 0L
        val exo = player ?: return 0L to 0L
        val dur = exo.duration
        if (dur > 0) {
            val target = (exo.currentPosition + deltaMs).coerceIn(0L, dur)
            exo.seekTo(target)
            return target to dur
        }
        return exo.currentPosition to 0L
    }

    fun toggleDecoderMode(): Boolean {
        val nextManualSw = !watchdog.manualSoftwareDecoder
        watchdog.setManualSoftwareDecoder(nextManualSw)
        val resumePos = if (!isLiveMode) currentPositionMs().coerceAtLeast(0L) else 0L
        rebuildPlayer(useSw = nextManualSw)
        replayCurrentAt(resumePos)
        return nextManualSw
    }

    fun toggleQualityMode(): Boolean {
        prefer1080p = !prefer1080p
        if (isLiveMode) {
            currentLive?.let { playLiveRoom(it) }
        } else {
            currentVideo?.let { playVideo(it) }
        }
        return prefer1080p
    }

    fun setAutoNextEnabled(enabled: Boolean) {
        autoNext = enabled
        if (!isLiveMode) {
            player?.repeatMode = if (enabled) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        }
    }

    fun isPlaying(): Boolean = player?.isPlaying == true
    fun currentPositionMs(): Long = player?.currentPosition ?: 0L
    fun durationMs(): Long = player?.duration ?: 0L
    fun bufferedPercentage(): Int = player?.bufferedPercentage ?: 0

    private fun releasePlayerOnly() {
        playerView.player = null
        player?.release()
        player = null
    }

    fun release() {
        try { activeCacheWriter?.cancel() } catch (_: Exception) {}
        prefetchExecutor.shutdownNow()
        releasePlayerOnly()
        try { simpleCache.release() } catch (_: Exception) {}
    }
}
