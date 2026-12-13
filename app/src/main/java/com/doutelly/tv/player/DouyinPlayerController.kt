package com.doutelly.tv.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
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
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class DouyinPlayerController(
    private val context: Context,
    private val playerView: PlayerView,
    private val onVideoEnded: () -> Unit,
    private val onStateChanged: (status: String, decoderInfo: String) -> Unit
) {
    companion object {
        private const val TAG = "DouyinPlayer"
        private const val PREFETCH_BYTES = 1_500_000L
        private const val MAX_CACHE_BYTES = 80L * 1024L * 1024L
    }

    private var player: ExoPlayer? = null
    private var currentVideo: DouyinVideo? = null
    private var currentLive: DouyinLiveRoom? = null
    private var isLiveMode: Boolean = false
    private var currentUrls: List<String> = emptyList()
    private var currentUrlIndex: Int = 0

    var useSoftwareDecoder: Boolean = false
        private set
    var prefer1080p: Boolean = false
        private set
    var autoNext: Boolean = true
    var activeDecoderName: String = "硬解"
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
        SimpleCache(
            dir,
            LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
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
        useSoftwareDecoder = preferSoftware
        releasePlayerOnly()

        val renderersFactory = DefaultRenderersFactory(context).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            if (preferSoftware) {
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

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                10_000,
                30_000,
                400,
                1_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val exo = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheDataSourceFactory))
            .build()

        exo.repeatMode = if (autoNext) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> onStateChanged("缓冲中...", activeDecoderName)
                    Player.STATE_READY -> onStateChanged(
                        if (exo.isPlaying) (if (isLiveMode) "直播中" else "播放中") else "已暂停",
                        activeDecoderName
                    )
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
                    val q = if (prefer1080p) "1080P" else "720P"
                    val tag = "${videoSize.width}×${videoSize.height} · $q · ${if (useSoftwareDecoder) "软解" else "硬解"}"
                    activeDecoderName = tag
                    onStateChanged(
                        if (exo.isPlaying) (if (isLiveMode) "直播中" else "播放中") else "就绪",
                        tag
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "Player error on url[$currentUrlIndex]: ${error.errorCodeName} - ${error.message}")
                if (currentUrlIndex + 1 < currentUrls.size) {
                    currentUrlIndex++
                    Log.i(TAG, "Trying fallback url[$currentUrlIndex]: ${currentUrls[currentUrlIndex].take(90)}")
                    if (isLiveMode) {
                        playLiveUrlInternal(currentUrls[currentUrlIndex])
                    } else {
                        playUrlInternal(currentUrls[currentUrlIndex])
                    }
                } else if (!useSoftwareDecoder) {
                    Log.i(TAG, "All URLs failed on HW, retrying with SW decoder")
                    useSoftwareDecoder = true
                    init(preferSoftware = true)
                    if (isLiveMode) {
                        currentLive?.let { playLiveRoom(it) }
                    } else {
                        currentVideo?.let { playVideo(it) }
                    }
                } else {
                    onStateChanged("播放失败: ${error.errorCodeName}", activeDecoderName)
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
                Log.i(TAG, "Video decoder initialized: $decoderName (${initializationDurationMs}ms)")
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                Log.i(TAG, "Video format: ${format.width}x${format.height} @ ${format.frameRate}fps bitrate=${format.bitrate} codec=${format.codecs}")
            }
        })

        player = exo
        playerView.player = exo
    }

    fun playVideo(video: DouyinVideo) {
        isLiveMode = false
        currentLive = null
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
        isLiveMode = true
        currentVideo = null
        currentLive = room
        try { activeCacheWriter?.cancel() } catch (_: Exception) {}
        currentUrls = room.buildStreamUrls(prefer1080p)
        currentUrlIndex = 0
        if (currentUrls.isEmpty()) {
            onStateChanged("无可用直播流地址", activeDecoderName)
            return
        }
        playLiveUrlInternal(currentUrls[0])
    }

    fun prefetchVideo(video: DouyinVideo?) {
        if (video == null || isLiveMode) return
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

    private fun playUrlInternal(url: String) {
        val exo = player ?: return
        Log.i(TAG, "Playing URL: ${url.take(110)}")
        exo.repeatMode = if (autoNext) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
        exo.setMediaItem(MediaItem.fromUri(Uri.parse(url)))
        exo.prepare()
        exo.playWhenReady = true
    }

    private fun playLiveUrlInternal(url: String) {
        val exo = player ?: return
        Log.i(TAG, "Playing LIVE URL: ${url.take(120)}")
        exo.repeatMode = Player.REPEAT_MODE_OFF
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
        useSoftwareDecoder = !useSoftwareDecoder
        init(preferSoftware = useSoftwareDecoder)
        if (isLiveMode) {
            currentLive?.let { playLiveRoom(it) }
        } else {
            currentVideo?.let { playVideo(it) }
        }
        return useSoftwareDecoder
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
