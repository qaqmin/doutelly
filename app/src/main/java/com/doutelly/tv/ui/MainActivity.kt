package com.doutelly.tv.ui

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.doutelly.tv.R
import com.doutelly.tv.databinding.ActivityMainBinding
import com.doutelly.tv.engine.DouyinWebEngine
import com.doutelly.tv.lan.LanCompanionServer
import com.doutelly.tv.model.DouyinComment
import com.doutelly.tv.model.DouyinJsonParser
import com.doutelly.tv.model.DouyinLiveRoom
import com.doutelly.tv.model.DouyinUserInfo
import com.doutelly.tv.model.DouyinVideo
import com.doutelly.tv.player.DouyinPlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "DouTellyMain"
        private val CHANNEL_MAP = linkedMapOf(
            "300203" to "📚 知识",
            "300205" to "🎮 游戏",
            "300204" to "🍜 美食",
            "300206" to "🎌 二次元",
            "300209" to "🎵 音乐",
            "300207" to "⚽ 体育"
        )
    }

    enum class ChannelTab(val label: String) {
        RECOMMEND("🔥 推荐"),
        LIVE_HOT("🔴 热门直播"),
        LIVE_FOLLOW("📡 关注直播"),
        FOLLOW("⭐ 关注"),
        LIKES("❤️ 喜欢"),
        FAVORITES("📦 收藏"),
        HISTORY("🕒 历史"),
        CHANNEL("🎬 精选分区"),
        SEARCH("🔍 搜索"),
        AUTHOR("👤 TA的作品")
    }

    enum class ContentFilter(val label: String, val menuLabel: String) {
        ALL("全部", "🎞️ 过滤: 全部视频"),
        HORIZONTAL("仅横屏", "🎞️ 过滤: 仅横屏长视频"),
        VERTICAL("仅竖屏", "🎞️ 过滤: 仅竖屏短视频")
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var engine: DouyinWebEngine
    private lateinit var player: DouyinPlayerController
    private lateinit var lanServer: LanCompanionServer

    private val videos = mutableListOf<DouyinVideo>()
    private val liveRooms = mutableListOf<DouyinLiveRoom>()
    private var currentIndex = -1
    private var currentTab = ChannelTab.RECOMMEND
    private var currentFilter = ContentFilter.ALL
    private var currentSearchKeyword = ""
    private var currentAuthorSecUid = ""
    private var currentAuthorName = ""
    private var currentChannelTagId = "300203"
    private var currentChannelName = "知识"
    private var autoPlayNext = true
    private var currentUser = DouyinUserInfo(isLoggedIn = false)
    private var isLoadingMore = false
    private var consecutiveFilterRetries = 0
    private var currentDanmakuCount = 0
    private var liveDanmakuCounter = 0
    private var lastBackPressMs = 0L

    private val uiHandler = Handler(Looper.getMainLooper())
    private var loadJob: Job? = null
    private var qrPollJob: Job? = null
    private var backdropJob: Job? = null
    private var danmakuJob: Job? = null
    private var activeLoginDialog: AlertDialog? = null

    private fun isLiveTab(): Boolean =
        currentTab == ChannelTab.LIVE_HOT || currentTab == ChannelTab.LIVE_FOLLOW

    private val hideHudRunnable = Runnable {
        if (binding.quickActionBar.visibility != View.VISIBLE) {
            binding.tvCenterHud.visibility = View.GONE
        }
    }

    private val hideChromeRunnable = Runnable {
        if (binding.quickActionBar.visibility != View.VISIBLE &&
            binding.drawerMenu.visibility != View.VISIBLE &&
            binding.drawerComments.visibility != View.VISIBLE
        ) {
            binding.topBarOverlay.animate().alpha(0f).setDuration(300).withEndAction {
                binding.topBarOverlay.visibility = View.INVISIBLE
            }.start()
            binding.bottomOverlay.animate().alpha(0f).setDuration(300).withEndAction {
                binding.bottomOverlay.visibility = View.INVISIBLE
            }.start()
        }
    }

    private fun showChromeTemporarily(delayMs: Long = 4000L) {
        uiHandler.removeCallbacks(hideChromeRunnable)
        binding.topBarOverlay.animate().cancel()
        binding.bottomOverlay.animate().cancel()
        binding.topBarOverlay.visibility = View.VISIBLE
        binding.bottomOverlay.visibility = View.VISIBLE
        binding.topBarOverlay.alpha = 1f
        binding.bottomOverlay.alpha = 1f
        if (delayMs > 0L) {
            uiHandler.postDelayed(hideChromeRunnable, delayMs)
        }
    }

    private val progressUpdater = object : Runnable {
        override fun run() {
            val playing = player.isPlaying()
            if (isLiveTab()) {
                binding.danmakuView.setLivePlaying(playing)
            } else {
                val dur = player.durationMs()
                val pos = player.currentPositionMs()
                val bufPct = player.bufferedPercentage()
                if (dur > 0) {
                    binding.progressPlayback.max = 1000
                    binding.progressPlayback.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
                    binding.progressPlayback.secondaryProgress = (bufPct * 10).coerceIn(0, 1000)
                    binding.tvTimeProgress.text = "${DouyinJsonParser.formatTime(pos)} / ${DouyinJsonParser.formatTime(dur)}"
                }
                binding.danmakuView.syncPosition(pos, playing)
            }
            uiHandler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupPlayer()
        setupEngine()
        setupLanServer()
        setupButtons()
        val prefs = getSharedPreferences("doutelly_prefs", MODE_PRIVATE)
        autoPlayNext = prefs.getBoolean("auto_play_next", true)
        player.setAutoNextEnabled(autoPlayNext)
        binding.btnToggleAutoNext.text = if (autoPlayNext) "🔁 连播: 自动下一条" else "🔂 连播: 单曲循环"

        val savedDanmaku = prefs.getBoolean("danmaku_enabled", true)
        binding.danmakuView.danmakuEnabled = savedDanmaku
        binding.btnToggleDanmaku.text = if (savedDanmaku) "🗯️ 弹幕: 开启" else "🗯️ 弹幕: 关闭"
        binding.btnQuickDanmaku.text = if (savedDanmaku) "🗯️ 弹幕: 开" else "🗯️ 弹幕: 关"

        val savedHalf = prefs.getBoolean("danmaku_half", true)
        binding.danmakuView.halfScreenOnly = savedHalf
        binding.btnToggleDanmakuArea.text = if (savedHalf) "📐 弹幕区: 上半屏 (防遮字幕)" else "📐 弹幕区: 全屏滚动"

        val filterOrd = prefs.getInt("content_filter", 0).coerceIn(0, ContentFilter.values().lastIndex)
        currentFilter = ContentFilter.values()[filterOrd]
        binding.btnToggleFilter.text = currentFilter.menuLabel

        if (prefs.getBoolean("prefer_1080p", false)) {
            val is1080 = player.toggleQualityMode()
            binding.btnToggleQuality.text = if (is1080) "📺 画质: 1080P 高清 (切720P)" else "📺 画质: 720P 极速 (切1080P)"
            binding.btnQuickQuality.text = if (is1080) "📺 画质: 1080P高清" else "📺 画质: 720P极速"
        }

        uiHandler.post(progressUpdater)
    }

    private fun setupPlayer() {
        player = DouyinPlayerController(
            context = this,
            playerView = binding.playerView,
            onVideoEnded = {
                runOnUiThread { if (!isLiveTab()) playNext() }
            },
            onStateChanged = { status, decoder ->
                runOnUiThread {
                    binding.tvPlayerState.text = "$status · $decoder"
                    binding.loadingSpinner.visibility =
                        if (status.contains("缓冲")) View.VISIBLE else View.GONE
                    if (status == "播放中" || status == "直播中") {
                        dismissSplash()
                    }
                }
            }
        )
        player.init(preferSoftware = false)
    }

    private fun setupEngine() {
        engine = DouyinWebEngine(
            context = this,
            mainWebView = binding.hiddenMainWebView,
            ssoWebView = binding.hiddenSsoWebView,
            liveWebView = binding.hiddenLiveWebView,
            onPassiveFeedCaptured = { captured ->
                Log.i(TAG, "Passive feed arrived: ${captured.size}")
                if (currentTab == ChannelTab.RECOMMEND) {
                    appendVideos(captured, autoStartIfEmpty = true)
                }
            },
            onPassiveLiveCaptured = { captured ->
                // Do not let unranked single-partition passive response hijack TopLive viewer-count ranking
                Log.d(TAG, "Passive live rooms observed: ${captured.size}")
            },
            onLiveDanmakuReceived = { text ->
                if (isLiveTab()) {
                    liveDanmakuCounter++
                    binding.danmakuView.pushLiveDanmaku(text)
                    if (liveDanmakuCounter <= 3 || liveDanmakuCounter % 15 == 0) {
                        Log.i(TAG, "Live danmaku #$liveDanmakuCounter rendered: $text")
                    }
                }
            },
            onEngineStatusChanged = { msg ->
                binding.tvEngineStatus.text = msg
                if (binding.splashOverlay.visibility == View.VISIBLE) {
                    binding.tvSplashStatus.text = msg
                }
                if (engine.isEngineReady && !isLiveTab() && videos.isEmpty() && !isLoadingMore) {
                    loadCurrentTab(reset = true)
                }
                if (engine.isEngineReady) {
                    refreshUserProfile()
                }
            }
        )
        engine.init()
    }

    private fun setupLanServer() {
        lanServer = LanCompanionServer(
            port = 8990,
            onSmsSendRequested = { phone, cb ->
                engine.triggerSmsSend(phone, cb)
            },
            onSmsVerifyRequested = { code, cb ->
                engine.triggerSmsVerify(code) { ok, msg ->
                    cb(ok, msg)
                    if (ok) {
                        runOnUiThread {
                            Toast.makeText(this, "正在验证短信登录...", Toast.LENGTH_SHORT).show()
                            lifecycleScope.launch {
                                repeat(12) {
                                    delay(1500)
                                    if (engine.hasSessionCookie()) {
                                        refreshUserProfile()
                                        Toast.makeText(this@MainActivity, "抖音短信登录成功！", Toast.LENGTH_LONG).show()
                                        activeLoginDialog?.dismiss()
                                        loadCurrentTab(reset = true)
                                        return@launch
                                    }
                                }
                            }
                        }
                    }
                }
            },
            onCastLinkReceived = { text, cb ->
                lifecycleScope.launch {
                    val (video, msg) = engine.resolveShareTextToVideo(text)
                    cb(video != null, msg)
                    if (video != null) {
                        runOnUiThread {
                            activeLoginDialog?.dismiss()
                            closeDrawers()
                            if (isLiveTab()) {
                                engine.stopLiveSession()
                                currentTab = ChannelTab.RECOMMEND
                            }
                            videos.removeAll { it.awemeId == video.awemeId }
                            val insertIdx = if (currentIndex >= 0 && currentIndex < videos.size) currentIndex + 1 else 0
                            videos.add(insertIdx, video)
                            playAt(insertIdx)
                            Toast.makeText(this@MainActivity, "🚀 手机投屏：@${video.authorName}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            },
            onSearchReceived = { keyword ->
                runOnUiThread {
                    Toast.makeText(this, "手机推送搜索：$keyword", Toast.LENGTH_SHORT).show()
                    activeLoginDialog?.dismiss()
                    performSearch(keyword)
                }
            },
            onRemoteAction = { action ->
                runOnUiThread {
                    when {
                        action == "next" -> playNext()
                        action == "prev" -> playPrevious()
                        action == "play_pause" -> player.togglePlayPause()
                        action == "recommend" -> switchTab(ChannelTab.RECOMMEND)
                        action == "live_hot" -> switchTab(ChannelTab.LIVE_HOT)
                        action == "danmaku" -> toggleDanmaku()
                        action.startsWith("channel_") -> {
                            val tid = action.removePrefix("channel_")
                            val name = CHANNEL_MAP[tid] ?: "精选"
                            switchToChannel(tid, name)
                        }
                    }
                }
            },
            getLoginStatusJson = {
                val logged = engine.hasSessionCookie()
                val nick = currentUser.nickname.replace("\"", "")
                """{"loggedIn":$logged,"nickname":"$nick"}"""
            }
        )
        lanServer.start()
        binding.tvLanHint.text = "手机伴侣: ${lanServer.getUrl()}"
    }

    private fun setupButtons() {
        // Quick Action Bar (visible on pause)
        binding.btnQuickMenu.setOnClickListener {
            hideQuickBar()
            openLeftDrawer()
        }
        binding.btnQuickComments.setOnClickListener {
            if (isLiveTab()) {
                Toast.makeText(this, "直播间请直接查看屏幕实时弹幕", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            hideQuickBar()
            openCommentsDrawer()
        }
        binding.btnQuickAuthor.setOnClickListener {
            hideQuickBar()
            val v = videos.getOrNull(currentIndex)
            if (isLiveTab() || v == null || v.authorSecUid.isBlank()) {
                Toast.makeText(this, "当前内容暂不支持查看作者作品", Toast.LENGTH_SHORT).show()
            } else {
                currentAuthorSecUid = v.authorSecUid
                currentAuthorName = v.authorName
                currentTab = ChannelTab.AUTHOR
                loadCurrentTab(reset = true)
                Toast.makeText(this, "正在进入 @${v.authorName} 的作品", Toast.LENGTH_SHORT).show()
            }
        }
        binding.btnQuickDanmaku.setOnClickListener {
            toggleDanmaku()
        }
        binding.btnQuickQuality.setOnClickListener {
            toggleQuality()
        }
        binding.btnQuickResume.setOnClickListener {
            hideQuickBar()
            val playing = player.togglePlayPause()
            if (!playing) player.togglePlayPause()
            binding.tvCenterHud.visibility = View.GONE
            showChromeTemporarily(2000L)
        }

        // Left Channel Drawer
        binding.btnTabRecommend.setOnClickListener {
            switchTab(ChannelTab.RECOMMEND)
        }
        binding.btnTabChannel.setOnClickListener {
            closeDrawers()
            showChannelPickerDialog()
        }
        binding.btnTabLiveHot.setOnClickListener {
            switchTab(ChannelTab.LIVE_HOT)
        }
        binding.btnTabLiveFollow.setOnClickListener {
            closeDrawers()
            if (!engine.hasSessionCookie()) {
                Toast.makeText(this, "请先登录抖音账号以查看关注开播", Toast.LENGTH_SHORT).show()
                showLoginDialog()
                return@setOnClickListener
            }
            switchTab(ChannelTab.LIVE_FOLLOW)
        }
        binding.btnTabFollow.setOnClickListener {
            closeDrawers()
            if (!engine.hasSessionCookie()) {
                Toast.makeText(this, "请先登录抖音账号以查看关注", Toast.LENGTH_SHORT).show()
                showLoginDialog()
                return@setOnClickListener
            }
            switchTab(ChannelTab.FOLLOW)
        }
        binding.btnTabLikes.setOnClickListener {
            closeDrawers()
            if (!engine.hasSessionCookie()) {
                Toast.makeText(this, "请先登录抖音账号以查看喜欢", Toast.LENGTH_SHORT).show()
                showLoginDialog()
                return@setOnClickListener
            }
            switchTab(ChannelTab.LIKES)
        }
        binding.btnTabFavorites.setOnClickListener {
            closeDrawers()
            if (!engine.hasSessionCookie()) {
                Toast.makeText(this, "请先登录抖音账号以查看收藏", Toast.LENGTH_SHORT).show()
                showLoginDialog()
                return@setOnClickListener
            }
            switchTab(ChannelTab.FAVORITES)
        }
        binding.btnTabHistory.setOnClickListener {
            closeDrawers()
            if (!engine.hasSessionCookie()) {
                Toast.makeText(this, "请先登录抖音账号以查看观看历史", Toast.LENGTH_SHORT).show()
                showLoginDialog()
                return@setOnClickListener
            }
            switchTab(ChannelTab.HISTORY)
        }
        binding.btnTabSearch.setOnClickListener {
            closeDrawers()
            showSearchDialog()
        }
        binding.btnAccountLogin.setOnClickListener {
            closeDrawers()
            showLoginDialog()
        }
        binding.btnToggleFilter.setOnClickListener {
            cycleContentFilter()
        }
        binding.btnToggleAutoNext.setOnClickListener {
            autoPlayNext = !autoPlayNext
            player.setAutoNextEnabled(autoPlayNext)
            getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("auto_play_next", autoPlayNext).apply()
            binding.btnToggleAutoNext.text = if (autoPlayNext) "🔁 连播: 自动下一条" else "🔂 连播: 单曲循环"
            Toast.makeText(this, if (autoPlayNext) "已开启自动连播下一条" else "已切换为单条循环播放", Toast.LENGTH_SHORT).show()
        }
        binding.btnToggleDanmaku.setOnClickListener {
            toggleDanmaku()
        }
        binding.btnToggleDanmakuArea.setOnClickListener {
            val half = !binding.danmakuView.halfScreenOnly
            binding.danmakuView.halfScreenOnly = half
            getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("danmaku_half", half).apply()
            binding.btnToggleDanmakuArea.text = if (half) "📐 弹幕区: 上半屏 (防遮字幕)" else "📐 弹幕区: 全屏滚动"
            Toast.makeText(this, if (half) "弹幕区：上半屏（防遮挡字幕）" else "弹幕区：全屏滚动", Toast.LENGTH_SHORT).show()
        }
        binding.btnToggleQuality.setOnClickListener {
            toggleQuality()
        }
        binding.btnToggleDecoder.setOnClickListener {
            val isSw = player.toggleDecoderMode()
            binding.btnToggleDecoder.text = if (isSw) "⚡ 解码: 软件解码 (切硬解)" else "⚡ 解码: 硬件解码 (切软解)"
            Toast.makeText(this, if (isSw) "已切换为软件解码" else "已切换为硬件解码", Toast.LENGTH_SHORT).show()
        }
        binding.btnCheckUpdate.setOnClickListener {
            closeDrawers()
            checkGithubUpdate()
        }
        binding.btnToggleAutoNext.setOnClickListener {
            val next = !player.autoNext
            player.setAutoNextEnabled(next)
            binding.btnToggleAutoNext.text = if (next) "🔄 连播: 播完自动下一条" else "🔁 连播: 单曲循环"
        }
        binding.btnRefreshFeed.setOnClickListener {
            closeDrawers()
            loadCurrentTab(reset = true)
        }
    }

    private fun switchTab(tab: ChannelTab) {
        val wasLive = isLiveTab()
        closeDrawers()
        currentTab = tab
        if (wasLive && !isLiveTab()) {
            engine.stopLiveSession()
        }
        loadCurrentTab(reset = true)
    }

    private fun cycleContentFilter() {
        val values = ContentFilter.values()
        currentFilter = values[(currentFilter.ordinal + 1) % values.size]
        getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putInt("content_filter", currentFilter.ordinal).apply()
        binding.btnToggleFilter.text = currentFilter.menuLabel
        consecutiveFilterRetries = 0
        Toast.makeText(this, "内容过滤：${currentFilter.label}", Toast.LENGTH_SHORT).show()
        closeDrawers()
        if (!isLiveTab()) {
            loadCurrentTab(reset = true)
        }
    }

    private fun toggleDanmaku() {
        val enabled = !binding.danmakuView.danmakuEnabled
        binding.danmakuView.danmakuEnabled = enabled
        getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("danmaku_enabled", enabled).apply()
        binding.btnToggleDanmaku.text = if (enabled) "🗯️ 弹幕: 开启" else "🗯️ 弹幕: 关闭"
        binding.btnQuickDanmaku.text = if (enabled) "🗯️ 弹幕: 开" else "🗯️ 弹幕: 关"
        Toast.makeText(this, if (enabled) "已开启弹幕" else "已关闭弹幕", Toast.LENGTH_SHORT).show()
    }

    private fun toggleQuality() {
        val is1080 = player.toggleQualityMode()
        getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("prefer_1080p", is1080).apply()
        binding.btnToggleQuality.text = if (is1080) "📺 画质: 1080P 高清 (切720P)" else "📺 画质: 720P 极速 (切1080P)"
        binding.btnQuickQuality.text = if (is1080) "📺 画质: 1080P高清" else "📺 画质: 720P极速"
        Toast.makeText(this, if (is1080) "已切至 1080P 高清" else "已切至 720P 极速缓冲", Toast.LENGTH_SHORT).show()
    }

    private fun hideQuickBar() {
        binding.quickActionBar.visibility = View.GONE
    }

    private fun matchesFilter(v: DouyinVideo): Boolean = when (currentFilter) {
        ContentFilter.ALL -> true
        ContentFilter.HORIZONTAL -> v.isHorizontal
        ContentFilter.VERTICAL -> !v.isHorizontal
    }

    private fun refreshUserProfile() {
        lifecycleScope.launch {
            val info = engine.fetchSelfProfile()
            currentUser = info
            binding.btnAccountLogin.text = if (info.isLoggedIn) {
                "👤 账号: ${info.nickname.ifBlank { "已登录" }}"
            } else {
                "📱 扫码 / 手机登录"
            }
        }
    }

    private fun loadCurrentTab(reset: Boolean) {
        if (reset) {
            // Cancel any in-flight background prefetch so filter/tab switches always reset cleanly!
            loadJob?.cancel()
            isLoadingMore = false
            consecutiveFilterRetries = 0
            binding.loadingSpinner.visibility = View.VISIBLE
            videos.clear()
            liveRooms.clear()
            currentIndex = -1
            binding.danmakuView.clear()
            binding.ivVerticalBackdrop.visibility = View.GONE
            binding.scrimVerticalBackdrop.visibility = View.GONE
            val filterHint = if (!isLiveTab() && currentFilter != ContentFilter.ALL) " · ${currentFilter.label}" else ""
            binding.tvChannelBadge.text = "${currentTab.label}$filterHint · 加载中..."
            showChromeTemporarily(0L)
        } else if (isLoadingMore) {
            return
        }

        isLoadingMore = true
        val targetTab = currentTab
        loadJob = lifecycleScope.launch {
            var addedCount = 0
            var rawCount = 0
            try {
                if (targetTab == ChannelTab.LIVE_HOT || targetTab == ChannelTab.LIVE_FOLLOW) {
                    val fetched = if (targetTab == ChannelTab.LIVE_HOT) {
                        engine.fetchHotLiveRooms(offset = liveRooms.size)
                    } else {
                        engine.fetchFollowLiveRooms()
                    }
                    if (currentTab != targetTab) return@launch
                    rawCount = fetched.size
                    if (fetched.isNotEmpty()) {
                        addedCount = appendLiveRooms(fetched, autoStartIfEmpty = reset || currentIndex < 0)
                    } else if (liveRooms.isEmpty()) {
                        binding.tvChannelBadge.text = "${currentTab.label} · 暂无开播 (按菜单刷新)"
                    }
                } else {
                    val fetched = when (targetTab) {
                        ChannelTab.RECOMMEND -> engine.fetchRecommendFeed(12)
                        ChannelTab.FOLLOW -> engine.fetchFollowFeed(0L)
                        ChannelTab.LIKES -> {
                            if (currentUser.secUid.isBlank()) currentUser = engine.fetchSelfProfile()
                            if (currentUser.secUid.isNotBlank()) engine.fetchUserLikes(currentUser.secUid) else emptyList()
                        }
                        ChannelTab.FAVORITES -> engine.fetchUserCollections(0L)
                        ChannelTab.HISTORY -> engine.fetchWatchHistory(0L)
                        ChannelTab.AUTHOR -> {
                            if (currentAuthorSecUid.isNotBlank()) engine.fetchAuthorVideos(currentAuthorSecUid, 0L) else emptyList()
                        }
                        ChannelTab.CHANNEL -> engine.fetchChannelFeed(currentChannelTagId, 12)
                        ChannelTab.SEARCH -> {
                            if (currentSearchKeyword.isNotBlank()) engine.searchVideos(currentSearchKeyword, videos.size) else emptyList()
                        }
                        else -> emptyList()
                    }
                    if (currentTab != targetTab) return@launch
                    rawCount = fetched.size
                    if (fetched.isNotEmpty()) {
                        addedCount = appendVideos(fetched, autoStartIfEmpty = reset || currentIndex < 0)
                    } else if (videos.isEmpty()) {
                        binding.tvChannelBadge.text = "${currentTab.label} · 暂无数据 (按菜单刷新)"
                    }
                }
            } catch (_: CancellationException) {
                return@launch
            } finally {
                isLoadingMore = false
                if (!isLiveTab() && videos.isEmpty()) binding.loadingSpinner.visibility = View.GONE
                if (isLiveTab() && liveRooms.isEmpty()) binding.loadingSpinner.visibility = View.GONE

                if (!isLiveTab() && currentTab == ChannelTab.RECOMMEND) {
                    if (rawCount > 0 && addedCount == 0 && consecutiveFilterRetries < 4) {
                        consecutiveFilterRetries++
                        Log.i(TAG, "Filter(${currentFilter.label}) skipped batch, auto-retrying #$consecutiveFilterRetries")
                        delay(700)
                        if (!isLoadingMore && currentTab == ChannelTab.RECOMMEND) loadCurrentTab(reset = false)
                    } else if (videos.isNotEmpty() && videos.size - currentIndex < 6) {
                        consecutiveFilterRetries = 0
                        delay(1200)
                        if (!isLoadingMore && currentTab == ChannelTab.RECOMMEND) loadCurrentTab(reset = false)
                    } else if (videos.isEmpty() && currentFilter != ContentFilter.ALL && consecutiveFilterRetries >= 4) {
                        binding.tvChannelBadge.text = "${currentTab.label} · 未刷到${currentFilter.label} (按菜单刷新)"
                    }
                }
            }
        }
    }

    private fun appendVideos(newItems: List<DouyinVideo>, autoStartIfEmpty: Boolean): Int {
        val existingIds = videos.map { it.awemeId }.toHashSet()
        val unique = newItems.filter { it.awemeId !in existingIds && matchesFilter(it) }
        Log.i(TAG, "appendVideos raw=${newItems.size} matched(${currentFilter.label})=${unique.size}")
        if (unique.isEmpty()) return 0
        consecutiveFilterRetries = 0
        videos.addAll(unique)
        if (autoStartIfEmpty && currentIndex < 0 && videos.isNotEmpty()) {
            playAt(0)
        } else {
            updateVideoHud()
            videos.getOrNull(currentIndex + 1)?.let { player.prefetchVideo(it) }
        }
        return unique.size
    }

    private fun appendLiveRooms(newItems: List<DouyinLiveRoom>, autoStartIfEmpty: Boolean): Int {
        val existingIds = liveRooms.map { it.roomId.ifBlank { it.webRid } }.toHashSet()
        val unique = newItems.filter { it.roomId.ifBlank { it.webRid } !in existingIds }
        Log.i(TAG, "appendLiveRooms raw=${newItems.size} added=${unique.size}")
        if (unique.isEmpty()) return 0
        liveRooms.addAll(unique)
        if (autoStartIfEmpty && currentIndex < 0 && liveRooms.isNotEmpty()) {
            playLiveAt(0)
        } else {
            updateLiveHud()
        }
        return unique.size
    }

    private fun playAt(index: Int) {
        if (index < 0 || index >= videos.size) return
        hideQuickBar()
        binding.tvCenterHud.visibility = View.GONE
        binding.progressPlayback.visibility = View.VISIBLE
        currentIndex = index
        currentDanmakuCount = 0
        val v = videos[index]
        updateVideoHud()
        showChromeTemporarily(4000L)
        updateVerticalBackdrop(v, index)
        loadVideoDanmaku(v, index)
        player.playVideo(v)

        videos.getOrNull(currentIndex + 1)?.let { player.prefetchVideo(it) }

        if (videos.size - currentIndex <= 5 && !isLoadingMore) {
            loadCurrentTab(reset = false)
        }
    }

    private fun playLiveAt(index: Int) {
        if (index < 0 || index >= liveRooms.size) return
        hideQuickBar()
        binding.tvCenterHud.visibility = View.GONE
        binding.progressPlayback.visibility = View.GONE
        binding.ivVerticalBackdrop.visibility = View.GONE
        binding.scrimVerticalBackdrop.visibility = View.GONE
        danmakuJob?.cancel()
        backdropJob?.cancel()
        binding.danmakuView.clear()
        liveDanmakuCounter = 0
        currentIndex = index

        val room = liveRooms[index]
        Log.i(TAG, "Entering LiveRoom[$index]: @${room.anchorName} (${room.webRid}) title=${room.title} hls=${room.hlsUrls.size} flv=${room.flvUrls.size}")
        updateLiveHud()
        showChromeTemporarily(4000L)
        player.playLiveRoom(room)

        if (currentTab == ChannelTab.LIVE_HOT && liveRooms.size - currentIndex <= 3 && !isLoadingMore) {
            loadCurrentTab(reset = false)
        }
    }

    private fun updateVerticalBackdrop(v: DouyinVideo, targetIndex: Int) {
        backdropJob?.cancel()
        if (!v.isHorizontal && v.coverUrl.isNotBlank()) {
            binding.scrimVerticalBackdrop.visibility = View.VISIBLE
            backdropJob = lifecycleScope.launch {
                val bmp = BackdropBlurHelper.loadBlurredCover(v.coverUrl)
                if (!isLiveTab() && currentIndex == targetIndex && bmp != null) {
                    binding.ivVerticalBackdrop.setImageBitmap(bmp)
                    binding.ivVerticalBackdrop.alpha = 0f
                    binding.ivVerticalBackdrop.visibility = View.VISIBLE
                    binding.ivVerticalBackdrop.animate().alpha(1f).setDuration(220).start()
                    Log.i(TAG, "Vertical blurred backdrop applied for ${v.awemeId} (${v.width}x${v.height})")
                }
            }
        } else {
            binding.ivVerticalBackdrop.visibility = View.GONE
            binding.ivVerticalBackdrop.setImageBitmap(null)
            binding.scrimVerticalBackdrop.visibility = View.GONE
        }
    }

    private fun loadVideoDanmaku(v: DouyinVideo, targetIndex: Int) {
        danmakuJob?.cancel()
        binding.danmakuView.clear()
        danmakuJob = lifecycleScope.launch {
            val list = engine.fetchDanmaku(v.awemeId, v.durationMs)
            if (!isLiveTab() && currentIndex == targetIndex) {
                currentDanmakuCount = list.size
                if (list.isNotEmpty()) {
                    binding.danmakuView.setDanmakuList(list)
                    updateVideoHud()
                }
            }
        }
    }

    private fun playNext() {
        if (isLiveTab()) {
            if (liveRooms.isEmpty()) {
                loadCurrentTab(reset = true)
                return
            }
            if (currentIndex + 1 < liveRooms.size) {
                playLiveAt(currentIndex + 1)
            } else {
                Toast.makeText(this, "正在加载更多直播间...", Toast.LENGTH_SHORT).show()
                loadCurrentTab(reset = false)
            }
            return
        }
        if (videos.isEmpty()) {
            loadCurrentTab(reset = true)
            return
        }
        if (currentIndex + 1 < videos.size) {
            playAt(currentIndex + 1)
        } else {
            Toast.makeText(this, "正在加载更多视频...", Toast.LENGTH_SHORT).show()
            loadCurrentTab(reset = false)
        }
    }

    private fun playPrevious() {
        if (isLiveTab()) {
            if (currentIndex > 0) {
                playLiveAt(currentIndex - 1)
            } else {
                Toast.makeText(this, "已经是第一个直播间了", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (currentIndex > 0) {
            playAt(currentIndex - 1)
        } else {
            Toast.makeText(this, "已经是第一条视频了", Toast.LENGTH_SHORT).show()
        }
    }

    private fun seekInteractive(deltaMs: Long) {
        if (isLiveTab()) {
            showChromeTemporarily(3000L)
            return
        }
        val (target, dur) = player.seekBy(deltaMs)
        if (dur > 0) {
            binding.danmakuView.onSeek(target)
            showChromeTemporarily(4000L)
            val icon = if (deltaMs > 0) "⏩ +10s" else "⏪ -10s"
            binding.tvCenterHud.text = "$icon   ${DouyinJsonParser.formatTime(target)} / ${DouyinJsonParser.formatTime(dur)}"
            binding.tvCenterHud.visibility = View.VISIBLE
            binding.progressPlayback.progress = ((target * 1000L) / dur).toInt().coerceIn(0, 1000)
            binding.tvTimeProgress.text = "${DouyinJsonParser.formatTime(target)} / ${DouyinJsonParser.formatTime(dur)}"
            uiHandler.removeCallbacks(hideHudRunnable)
            uiHandler.postDelayed(hideHudRunnable, 1500)
        }
    }

    private fun updateVideoHud() {
        val v = videos.getOrNull(currentIndex) ?: return
        val tabTitle = if (currentTab == ChannelTab.SEARCH && currentSearchKeyword.isNotBlank()) {
            "🔍 $currentSearchKeyword"
        } else currentTab.label
        val filterTag = if (currentFilter == ContentFilter.ALL) "" else " · ${currentFilter.label}"
        val dmTag = if (currentDanmakuCount > 0) " · 弹幕$currentDanmakuCount" else ""
        binding.tvChannelBadge.text = "$tabTitle$filterTag · ${currentIndex + 1}/${videos.size}$dmTag"
        binding.tvAuthor.text = "@${v.authorName}"
        binding.tvDesc.text = v.desc
        binding.tvStats.text =
            "❤ ${DouyinJsonParser.formatCount(v.diggCount)}   💬 ${DouyinJsonParser.formatCount(v.commentCount)}   ⭐ ${DouyinJsonParser.formatCount(v.collectCount)}   ↗ ${DouyinJsonParser.formatCount(v.shareCount)}"
    }

    private fun updateLiveHud() {
        val room = liveRooms.getOrNull(currentIndex) ?: return
        binding.tvChannelBadge.text = "${currentTab.label} · ${currentIndex + 1}/${liveRooms.size} · ${room.userCountStr}在线"
        binding.tvAuthor.text = "🔴 @${room.anchorName}"
        binding.tvDesc.text = room.title
        binding.tvStats.text = "👁 ${room.userCountStr} 在看   ·   房间号 ${room.webRid}"
        binding.tvTimeProgress.text = "🔴 LIVE 原画蓝光"
    }

    private fun dismissSplash() {
        if (binding.splashOverlay.visibility == View.VISIBLE) {
            binding.splashOverlay.animate().alpha(0f).setDuration(300).withEndAction {
                binding.splashOverlay.visibility = View.GONE
            }.start()
        }
    }

    private fun openLeftDrawer() {
        dismissSplash()
        hideQuickBar()
        binding.drawerComments.visibility = View.GONE
        binding.drawerMenu.visibility = View.VISIBLE
        binding.btnTabRecommend.requestFocus()
    }

    private fun openCommentsDrawer() {
        val v = videos.getOrNull(currentIndex) ?: return
        hideQuickBar()
        binding.drawerMenu.visibility = View.GONE
        binding.drawerComments.visibility = View.VISIBLE
        binding.tvCommentsTitle.text = "💬 精选评论 (${DouyinJsonParser.formatCount(v.commentCount)})"
        binding.tvCommentsEmpty.visibility = View.VISIBLE
        binding.tvCommentsEmpty.text = "正在加载评论..."
        binding.listComments.adapter = null

        lifecycleScope.launch {
            val comments = engine.fetchComments(v.awemeId)
            if (comments.isEmpty()) {
                binding.tvCommentsEmpty.visibility = View.VISIBLE
                binding.tvCommentsEmpty.text = "暂无评论或需要登录查看"
            } else {
                binding.tvCommentsEmpty.visibility = View.GONE
                val adapter = object : ArrayAdapter<DouyinComment>(this@MainActivity, android.R.layout.simple_list_item_2, android.R.id.text1, comments) {
                    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                        val view = super.getView(position, convertView, parent)
                        val c = comments[position]
                        val t1 = view.findViewById<TextView>(android.R.id.text1)
                        val t2 = view.findViewById<TextView>(android.R.id.text2)
                        val ip = if (c.ipLabel.isNotBlank()) " · ${c.ipLabel}" else ""
                        t1.text = "${c.userName}$ip   ❤ ${DouyinJsonParser.formatCount(c.diggCount)}"
                        t1.setTextColor(Color.parseColor("#00F2EA"))
                        t1.textSize = 14f
                        t2.text = c.text
                        t2.setTextColor(Color.WHITE)
                        t2.textSize = 16f
                        view.setPadding(16, 12, 16, 12)
                        return view
                    }
                }
                binding.listComments.adapter = adapter
                binding.listComments.requestFocus()
            }
        }
    }

    private fun closeDrawers(): Boolean {
        var closed = false
        if (binding.drawerMenu.visibility == View.VISIBLE) {
            binding.drawerMenu.visibility = View.GONE
            closed = true
        }
        if (binding.drawerComments.visibility == View.VISIBLE) {
            binding.drawerComments.visibility = View.GONE
            closed = true
        }
        if (binding.quickActionBar.visibility == View.VISIBLE) {
            binding.quickActionBar.visibility = View.GONE
            closed = true
        }
        if (closed) showChromeTemporarily(2500L)
        return closed
    }

    private fun showChannelPickerDialog() {
        val entries = CHANNEL_MAP.entries.toList()
        val labels = entries.map { it.value }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("🎬 选择大屏精选分区")
            .setItems(labels) { _, which ->
                val e = entries[which]
                switchToChannel(e.key, e.value)
            }
            .show()
    }

    private fun switchToChannel(tagId: String, name: String) {
        if (isLiveTab()) engine.stopLiveSession()
        currentChannelTagId = tagId
        currentChannelName = name
        currentTab = ChannelTab.CHANNEL
        loadCurrentTab(reset = true)
        Toast.makeText(this, "已切换至 $name 分区", Toast.LENGTH_SHORT).show()
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            hint = "输入搜索关键词（也可用手机访问 ${lanServer.getUrl()} 推送）"
            setText(currentSearchKeyword)
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            setPadding(32, 24, 32, 24)
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("🔍 搜索抖音视频")
            .setView(input)
            .setPositiveButton("搜索") { _, _ ->
                val kw = input.text.toString().trim()
                if (kw.isNotBlank()) performSearch(kw)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun performSearch(keyword: String) {
        if (isLiveTab()) engine.stopLiveSession()
        currentSearchKeyword = keyword
        currentTab = ChannelTab.SEARCH
        loadCurrentTab(reset = true)
    }

    private fun showLoginDialog() {
        qrPollJob?.cancel()
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_login, null)
        val ivDouyinQr = view.findViewById<ImageView>(R.id.ivDouyinQr)
        val tvQrStatus = view.findViewById<TextView>(R.id.tvQrStatus)
        val progressQr = view.findViewById<ProgressBar>(R.id.progressQr)
        val btnRefreshQr = view.findViewById<Button>(R.id.btnRefreshQr)
        val ivLanQr = view.findViewById<ImageView>(R.id.ivLanQr)
        val tvLanUrl = view.findViewById<TextView>(R.id.tvLanUrl)
        val btnLogout = view.findViewById<Button>(R.id.btnLogout)

        val lanUrl = lanServer.getUrl()
        tvLanUrl.text = lanUrl
        ivLanQr.setImageBitmap(QrBitmapHelper.generateQr(lanUrl, 340))

        btnLogout.visibility = if (engine.hasSessionCookie()) View.VISIBLE else View.GONE
        btnLogout.setOnClickListener {
            engine.clearCookiesAndLogout()
            currentUser = DouyinUserInfo(isLoggedIn = false)
            binding.btnAccountLogin.text = "📱 扫码 / 手机登录"
            Toast.makeText(this, "已退出登录", Toast.LENGTH_SHORT).show()
            activeLoginDialog?.dismiss()
        }

        var activeQrExpireMs = 0L
        var activeQrToken = ""
        var qrScanned = false

        fun renderQrSession(session: com.doutelly.tv.model.QrCodeSession, isAutoRenew: Boolean = false) {
            val bmp = if (session.qrUrl.isNotBlank()) {
                QrBitmapHelper.generateQr(session.qrUrl, 360)
            } else {
                QrBitmapHelper.decodeBase64Png(session.qrBase64)
            }
            if (bmp == null) {
                tvQrStatus.text = "二维码生成失败，请点击手动换码"
                return
            }
            progressQr.visibility = View.GONE
            ivDouyinQr.setImageBitmap(bmp)
            activeQrToken = session.token
            activeQrExpireMs = if (session.expireTimeMs > 0L) session.expireTimeMs else (System.currentTimeMillis() + 58_000L)
            qrScanned = false
            val remSec = ((activeQrExpireMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(1L)
            tvQrStatus.text = if (isAutoRenew) {
                "已自动更新最新二维码（剩余 ${remSec}s）\n请用手机抖音 App 扫码登录"
            } else {
                "请用手机抖音 App 扫码登录\n有效期剩余 ${remSec}s（到期自动换码）"
            }
        }

        fun onLoginConfirmed() {
            qrPollJob?.cancel()
            engine.onQrSessionUpdated = null
            engine.onQrPollStatusUpdated = null
            lifecycleScope.launch {
                tvQrStatus.text = "登录成功！正在同步账号..."
                delay(1800)
                refreshUserProfile()
                Toast.makeText(this@MainActivity, "抖音登录成功！", Toast.LENGTH_LONG).show()
                activeLoginDialog?.dismiss()
                loadCurrentTab(reset = true)
            }
        }

        engine.onQrSessionUpdated = { newSession ->
            if (activeLoginDialog?.isShowing == true && newSession.ok && newSession.token != activeQrToken) {
                renderQrSession(newSession, isAutoRenew = activeQrToken.isNotBlank())
            }
        }
        engine.onQrPollStatusUpdated = { st ->
            if (activeLoginDialog?.isShowing == true) {
                when (st.status) {
                    "2" -> {
                        qrScanned = true
                        tvQrStatus.text = "✅ 已扫码！请在手机抖音上点击确认登录"
                    }
                    "3" -> onLoginConfirmed()
                }
            }
        }

        fun startQrFlow(forceRefresh: Boolean = false) {
            qrPollJob?.cancel()
            progressQr.visibility = View.VISIBLE
            ivDouyinQr.setImageBitmap(null)
            activeQrExpireMs = 0L
            qrScanned = false
            tvQrStatus.text = if (forceRefresh) "正在获取全新官方二维码..." else "正在同步官方扫码二维码..."
            qrPollJob = lifecycleScope.launch {
                val session = engine.startQrLogin(forceRefresh = forceRefresh)
                if (!session.ok) {
                    progressQr.visibility = View.GONE
                    tvQrStatus.text = "${session.errorMsg}"
                    return@launch
                }
                renderQrSession(session, isAutoRenew = false)

                while (isActive) {
                    delay(1000)
                    val poll = engine.pollQrLogin(activeQrToken)
                    if (poll.status == "3") {
                        onLoginConfirmed()
                        return@launch
                    }
                    if (poll.status == "2") {
                        qrScanned = true
                        tvQrStatus.text = "✅ 已扫码！请在手机抖音上点击确认登录"
                        continue
                    }
                    if (!qrScanned && activeQrExpireMs > 0L) {
                        val remSec = (activeQrExpireMs - System.currentTimeMillis()) / 1000L
                        if (remSec > 3L) {
                            tvQrStatus.text = "请用手机抖音 App 扫码登录\n有效期剩余 ${remSec}s（到期自动换码）"
                        } else {
                            tvQrStatus.text = "二维码即将过期，正在自动续期换码..."
                        }
                    }
                }
            }
        }

        btnRefreshQr.setOnClickListener { startQrFlow(forceRefresh = true) }

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_NoActionBar)
            .setView(view)
            .setOnDismissListener {
                qrPollJob?.cancel()
                engine.onQrSessionUpdated = null
                engine.onQrPollStatusUpdated = null
                activeLoginDialog = null
            }
            .create()
        activeLoginDialog = dialog
        dialog.show()
        startQrFlow(forceRefresh = false)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val menuOpen = binding.drawerMenu.visibility == View.VISIBLE
            val commentsOpen = binding.drawerComments.visibility == View.VISIBLE
            val quickOpen = binding.quickActionBar.visibility == View.VISIBLE

            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    if (closeDrawers()) {
                        binding.tvCenterHud.visibility = View.GONE
                        return true
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressMs < 2000) {
                        finish()
                    } else {
                        lastBackPressMs = now
                        Toast.makeText(this, "再按一次返回键退出抖视", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }
                KeyEvent.KEYCODE_MENU -> {
                    if (menuOpen) closeDrawers() else openLeftDrawer()
                    return true
                }
            }

            if (!menuOpen && !commentsOpen && !quickOpen) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        playNext()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        playPrevious()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        seekInteractive(-10_000)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        seekInteractive(10_000)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        val playing = player.togglePlayPause()
                        if (!playing) {
                            showChromeTemporarily(0L)
                            binding.tvCenterHud.text = "⏸ 已暂停"
                            binding.tvCenterHud.visibility = View.VISIBLE
                            binding.quickActionBar.visibility = View.VISIBLE
                            binding.btnQuickResume.requestFocus()
                        } else {
                            binding.tvCenterHud.visibility = View.GONE
                            hideQuickBar()
                            showChromeTemporarily(2000L)
                        }
                        return true
                    }
                }
            } else if (menuOpen && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                closeDrawers()
                return true
            } else if (commentsOpen && event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                closeDrawers()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun checkGithubUpdate() {
        Toast.makeText(this, "正在检查 GitHub 最新版本...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val client = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val req = okhttp3.Request.Builder()
                    .url("https://api.github.com/repos/qaqmin/doutelly/releases/latest")
                    .header("User-Agent", "DouTelly-TV")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful || body.isBlank()) {
                        runOnUiThread { Toast.makeText(this@MainActivity, "检查更新失败 (HTTP ${resp.code})", Toast.LENGTH_SHORT).show() }
                        return@launch
                    }
                    val obj = com.google.gson.JsonParser.parseString(body).asJsonObject
                    val latestTag = obj.get("tag_name")?.asString.orEmpty()
                    val notes = obj.get("body")?.asString.orEmpty().take(400)
                    val curVer = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
                    val isNewer = latestTag.isNotBlank() && latestTag.removePrefix("v") != curVer.removePrefix("v")
                    Log.i(TAG, "checkGithubUpdate current=v$curVer latest=$latestTag newer=$isNewer")
                    runOnUiThread {
                        if (isNewer) {
                            AlertDialog.Builder(this@MainActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                .setTitle("发现新版本 $latestTag (当前 v$curVer)")
                                .setMessage(notes.ifBlank { "前往 github.com/qaqmin/doutelly/releases 下载最新正式版。" })
                                .setPositiveButton("知道了", null)
                                .show()
                        } else {
                            Toast.makeText(this@MainActivity, "当前已是最新版本 (v$curVer)", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "checkGithubUpdate err: ${e.message}")
                runOnUiThread { Toast.makeText(this@MainActivity, "检查更新超时，请稍后再试", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(progressUpdater)
        uiHandler.removeCallbacks(hideChromeRunnable)
        uiHandler.removeCallbacks(hideHudRunnable)
        loadJob?.cancel()
        qrPollJob?.cancel()
        backdropJob?.cancel()
        danmakuJob?.cancel()
        lanServer.stop()
        player.release()
        binding.hiddenMainWebView.destroy()
        binding.hiddenSsoWebView.destroy()
        binding.hiddenLiveWebView.destroy()
    }
}
