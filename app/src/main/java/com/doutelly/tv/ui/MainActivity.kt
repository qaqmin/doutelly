package com.doutelly.tv.ui

import android.app.ActivityManager
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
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
import com.doutelly.tv.BuildConfig
import com.doutelly.tv.R
import com.doutelly.tv.account.AccountProfileStore
import com.doutelly.tv.databinding.ActivityMainBinding
import com.doutelly.tv.engine.DouyinWebEngine
import com.doutelly.tv.lan.LanCompanionServer
import com.doutelly.tv.model.DouyinComment
import com.doutelly.tv.model.DouyinJsonParser
import com.doutelly.tv.model.DouyinLiveRoom
import com.doutelly.tv.model.DouyinUserInfo
import com.doutelly.tv.model.DouyinVideo
import com.doutelly.tv.player.DouyinPlayerController
import com.doutelly.tv.update.OtaReleaseInfo
import com.doutelly.tv.update.OtaUpdater
import com.doutelly.tv.update.OtaVersionHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "DouTellyMain"
        private const val REPO_URL = "https://github.com/qaqmin/doutelly"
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
    private lateinit var profileStore: AccountProfileStore
    private lateinit var touchController: TouchGestureController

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
    private var lowRamMode = false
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
        if (binding.quickActionBar.visibility != View.VISIBLE && !player.isTempSpeedBoostActive) {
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

    private fun showCenterHudToast(text: String, autoHideMs: Long = 1600L) {
        binding.tvCenterHud.text = text
        binding.tvCenterHud.visibility = View.VISIBLE
        uiHandler.removeCallbacks(hideHudRunnable)
        if (autoHideMs > 0L) {
            uiHandler.postDelayed(hideHudRunnable, autoHideMs)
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

        profileStore = AccountProfileStore(this)
        val prefs = getSharedPreferences("doutelly_prefs", MODE_PRIVATE)
        val autoLowRam = detectLowRamDevice()
        lowRamMode = prefs.getBoolean("low_ram_mode", autoLowRam)

        binding.tvDrawerVersion.text = "TV & 平板旗舰版 · v${BuildConfig.VERSION_NAME}"
        binding.btnCheckUpdate.text = "🚀 检查更新 (v${BuildConfig.VERSION_NAME})"
        updateLowRamButtonLabel()

        setupPlayer()
        setupEngine()
        setupLanServer()
        setupButtons()
        setupTvFocusPhysics()
        setupTouchGestures()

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

        updateSpeedLabels()
        uiHandler.post(progressUpdater)
    }

    private fun detectLowRamDevice(): Boolean {
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            am.isLowRamDevice || mi.totalMem in 1L..(2_300_000_000L)
        } catch (_: Exception) {
            false
        }
    }

    private fun updateLowRamButtonLabel() {
        binding.btnToggleLowRam.text = if (lowRamMode) {
            "🧠 内存模式: 低内存省电护航 (已开启)"
        } else {
            "🧠 内存模式: 标准性能 (切低内存)"
        }
    }

    private fun setupTvFocusPhysics() {
        val listener = View.OnFocusChangeListener { v, hasFocus ->
            v.animate()
                .scaleX(if (hasFocus) 1.035f else 1.0f)
                .scaleY(if (hasFocus) 1.035f else 1.0f)
                .setDuration(120)
                .start()
        }
        fun bindRecursive(root: View) {
            if (root is Button) {
                root.onFocusChangeListener = listener
            } else if (root is ViewGroup) {
                for (i in 0 until root.childCount) {
                    bindRecursive(root.getChildAt(i))
                }
            }
        }
        bindRecursive(binding.drawerMenu)
        bindRecursive(binding.quickActionBar)
    }

    private fun setupTouchGestures() {
        binding.tvChannelBadge.setOnClickListener {
            if (binding.drawerMenu.visibility == View.VISIBLE) closeDrawers() else openLeftDrawer()
        }
        touchController = TouchGestureController(
            activity = this,
            targetView = binding.touchGestureLayer,
            isBlocked = {
                binding.drawerMenu.visibility == View.VISIBLE ||
                    binding.drawerComments.visibility == View.VISIBLE ||
                    binding.splashOverlay.visibility == View.VISIBLE
            },
            onSingleTap = {
                if (binding.quickActionBar.visibility == View.VISIBLE) {
                    hideQuickBar()
                    binding.tvCenterHud.visibility = View.GONE
                    showChromeTemporarily(2200L)
                } else {
                    showChromeTemporarily(0L)
                    binding.quickActionBar.visibility = View.VISIBLE
                }
            },
            onDoubleTap = {
                togglePlayPauseWithHud()
            },
            onSwipeNext = {
                playNext()
            },
            onSwipePrevious = {
                playPrevious()
            },
            onLongPressBoostChanged = { active ->
                if (!isLiveTab()) {
                    player.setTempSpeedBoost(active)
                    if (active) {
                        showCenterHudToast("⏩ 2.0x 倍速播放中", autoHideMs = 0L)
                    } else {
                        binding.tvCenterHud.visibility = View.GONE
                    }
                }
            },
            onSeekPreview = { deltaMs, commit ->
                if (isLiveTab()) return@TouchGestureController
                val dur = player.durationMs()
                if (dur <= 0L) return@TouchGestureController
                val previewTarget = (player.currentPositionMs() + deltaMs).coerceIn(0L, dur)
                val sign = if (deltaMs >= 0) "+" else ""
                val sec = deltaMs / 1000L
                if (commit) {
                    seekInteractive(deltaMs)
                } else {
                    showCenterHudToast(
                        "⏱ ${sign}${sec}s   ${DouyinJsonParser.formatTime(previewTarget)} / ${DouyinJsonParser.formatTime(dur)}",
                        autoHideMs = 1200L
                    )
                }
            },
            onHudMessage = { msg ->
                showCenterHudToast(msg, autoHideMs = 1100L)
            }
        )
        touchController.attach()
    }

    private fun setupPlayer() {
        player = DouyinPlayerController(
            context = this,
            playerView = binding.playerView,
            lowRamMode = lowRamMode,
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
            },
            onDecoderNotice = { notice ->
                runOnUiThread {
                    showCenterHudToast("🛡️ $notice", autoHideMs = 2600L)
                }
            }
        )
        player.init(preferSoftware = false)
    }

    private fun setupEngine() {
        engine = DouyinWebEngine(
            context = this,
            mainWebView = binding.hiddenMainWebView,
            auxiliaryHost = binding.auxiliaryWebViewHost,
            lowRamMode = lowRamMode,
            onPassiveFeedCaptured = { captured ->
                Log.i(TAG, "Passive feed arrived: ${captured.size}")
                if (currentTab == ChannelTab.RECOMMEND) {
                    appendVideos(captured, autoStartIfEmpty = true)
                }
            },
            onPassiveLiveCaptured = { captured ->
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
                                        refreshUserProfile(saveProfile = true)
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
            onCookieReceived = { cookie, label, cb ->
                runOnUiThread {
                    engine.injectCookies(cookie)
                    lifecycleScope.launch {
                        delay(2000)
                        val info = engine.fetchSelfProfile()
                        currentUser = info
                        val saved = profileStore.upsertAndActivate(
                            uid = info.uid,
                            secUid = info.secUid,
                            nickname = info.nickname,
                            cookie = cookie,
                            customLabel = label
                        )
                        updateAccountLabels()
                        loadCurrentTab(reset = true)
                        Toast.makeText(this@MainActivity, "🍪 已保存并切换成员：${saved.label}", Toast.LENGTH_LONG).show()
                    }
                    cb(true, "已推送 Cookie 到电视，正在重载账号...")
                }
            },
            onProfileSwitchRequested = { profileId, cb ->
                runOnUiThread {
                    val switched = switchToFamilyProfile(profileId)
                    if (switched != null) {
                        cb(true, "已切换为：$switched")
                    } else {
                        cb(false, "未找到该成员配置")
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
                        action == "play_pause" -> togglePlayPauseWithHud()
                        action == "seek_back" -> seekInteractive(-10_000)
                        action == "seek_fwd" -> seekInteractive(10_000)
                        action == "vol_up" -> adjustVolume(AudioManager.ADJUST_RAISE)
                        action == "vol_down" -> adjustVolume(AudioManager.ADJUST_LOWER)
                        action == "mute" -> adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE)
                        action == "speed" -> cycleSpeedOrLiveLine()
                        action == "quality" -> toggleQuality()
                        action == "live_line" -> switchLiveLineWithHud()
                        action == "danmaku" -> toggleDanmaku()
                        action == "comments" -> if (!isLiveTab()) openCommentsDrawer()
                        action == "menu" -> if (binding.drawerMenu.visibility == View.VISIBLE) closeDrawers() else openLeftDrawer()
                        action == "back" -> closeDrawers()
                        action == "filter" -> cycleContentFilter()
                        action == "auto_next" -> toggleAutoNext()
                        action == "recommend" -> switchTab(ChannelTab.RECOMMEND)
                        action == "live_hot" -> switchTab(ChannelTab.LIVE_HOT)
                        action == "live_follow" -> switchTab(ChannelTab.LIVE_FOLLOW)
                        action.startsWith("channel_") -> {
                            val tid = action.removePrefix("channel_")
                            val name = CHANNEL_MAP[tid] ?: "精选"
                            switchToChannel(tid, name)
                        }
                    }
                }
            },
            getLoginStatusJson = {
                buildCompanionStatusJson()
            }
        )
        lanServer.start()
        binding.tvLanHint.text = "手机伴侣: ${lanServer.getUrl()}"
    }

    private fun buildCompanionStatusJson(): String {
        val logged = engine.hasSessionCookie()
        val activeId = profileStore.getActiveProfileId()
        val profilesArr = JSONArray()
        profilesArr.put(
            JSONObject()
                .put("id", AccountProfileStore.GUEST_ID)
                .put("label", "👤 访客模式")
                .put("active", !logged || activeId == AccountProfileStore.GUEST_ID)
        )
        profileStore.listProfiles().forEach { p ->
            profilesArr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("label", "⭐ ${p.label}")
                    .put("active", logged && activeId == p.id)
            )
        }
        val title = if (isLiveTab()) {
            liveRooms.getOrNull(currentIndex)?.title ?: "抖音直播"
        } else {
            videos.getOrNull(currentIndex)?.desc ?: "抖视大屏播放中"
        }
        val author = if (isLiveTab()) {
            liveRooms.getOrNull(currentIndex)?.let { "🔴 @${it.anchorName}" } ?: "@抖音直播"
        } else {
            videos.getOrNull(currentIndex)?.let { "@${it.authorName}" } ?: "@抖视 TV"
        }
        return JSONObject()
            .put("loggedIn", logged)
            .put("nickname", currentUser.nickname)
            .put("title", title)
            .put("author", author)
            .put("tab", currentTab.label)
            .put("playing", player.isPlaying())
            .put("speed", String.format("%.2g", player.playbackSpeed))
            .put("quality", if (isLiveTab()) player.currentLiveLineLabel() else (if (player.prefer1080p) "1080P" else "720P"))
            .put("profiles", profilesArr)
            .toString()
    }

    private fun adjustVolume(direction: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val pct = (cur * 100) / max
        showCenterHudToast(if (cur == 0) "🔇 已静音" else "🔊 音量 $pct%", autoHideMs = 1200L)
    }

    private fun setupButtons() {
        // Quick Action Bar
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
        binding.btnQuickSpeed.setOnClickListener {
            cycleSpeedOrLiveLine()
        }
        binding.btnQuickDanmaku.setOnClickListener {
            toggleDanmaku()
        }
        binding.btnQuickQuality.setOnClickListener {
            toggleQuality()
        }
        binding.btnQuickProfiles.setOnClickListener {
            hideQuickBar()
            showFamilyProfileDialog()
        }
        binding.btnQuickResume.setOnClickListener {
            hideQuickBar()
            val playing = player.togglePlayPause()
            if (!playing) player.togglePlayPause()
            binding.tvCenterHud.visibility = View.GONE
            showChromeTemporarily(2000L)
        }

        // Left Channel Drawer
        binding.btnTabRecommend.setOnClickListener { switchTab(ChannelTab.RECOMMEND) }
        binding.btnTabChannel.setOnClickListener {
            closeDrawers()
            showChannelPickerDialog()
        }
        binding.btnTabLiveHot.setOnClickListener { switchTab(ChannelTab.LIVE_HOT) }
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
        binding.btnFamilyProfiles.setOnClickListener {
            closeDrawers()
            showFamilyProfileDialog()
        }
        binding.btnAccountLogin.setOnClickListener {
            closeDrawers()
            showLoginDialog()
        }
        binding.btnToggleFilter.setOnClickListener { cycleContentFilter() }
        binding.btnToggleSpeed.setOnClickListener { cycleSpeedOrLiveLine() }
        binding.btnToggleAutoNext.setOnClickListener { toggleAutoNext() }
        binding.btnToggleDanmaku.setOnClickListener { toggleDanmaku() }
        binding.btnToggleDanmakuArea.setOnClickListener {
            val half = !binding.danmakuView.halfScreenOnly
            binding.danmakuView.halfScreenOnly = half
            getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("danmaku_half", half).apply()
            binding.btnToggleDanmakuArea.text = if (half) "📐 弹幕区: 上半屏 (防遮字幕)" else "📐 弹幕区: 全屏滚动"
            Toast.makeText(this, if (half) "弹幕区：上半屏（防遮挡字幕）" else "弹幕区：全屏滚动", Toast.LENGTH_SHORT).show()
        }
        binding.btnToggleQuality.setOnClickListener { toggleQuality() }
        binding.btnToggleDecoder.setOnClickListener {
            val isSw = player.toggleDecoderMode()
            binding.btnToggleDecoder.text = if (isSw) "⚡ 解码: 手动软解 (切回硬解)" else "⚡ 解码: 硬件解码 (看门狗护航)"
            Toast.makeText(this, if (isSw) "已切换为全程软件解码" else "已切回硬件解码（自动防异常护航）", Toast.LENGTH_SHORT).show()
        }
        binding.btnToggleLowRam.setOnClickListener {
            lowRamMode = !lowRamMode
            getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("low_ram_mode", lowRamMode).apply()
            updateLowRamButtonLabel()
            if (lowRamMode) engine.trimMemory()
            Toast.makeText(
                this,
                if (lowRamMode) "已开启低内存盒子模式（下次启动缓存降至24MB，立即释放闲置内存）" else "已切回标准性能模式",
                Toast.LENGTH_LONG
            ).show()
        }
        binding.btnCheckUpdate.setOnClickListener {
            closeDrawers()
            checkGithubUpdateWithOta()
        }
        binding.btnAboutOpenSource.setOnClickListener {
            closeDrawers()
            showAboutOpenSourceDialog()
        }
        binding.btnRefreshFeed.setOnClickListener {
            closeDrawers()
            loadCurrentTab(reset = true)
        }
    }

    private fun toggleAutoNext() {
        autoPlayNext = !autoPlayNext
        player.setAutoNextEnabled(autoPlayNext)
        getSharedPreferences("doutelly_prefs", MODE_PRIVATE).edit().putBoolean("auto_play_next", autoPlayNext).apply()
        binding.btnToggleAutoNext.text = if (autoPlayNext) "🔁 连播: 自动下一条" else "🔂 连播: 单曲循环"
        Toast.makeText(this, if (autoPlayNext) "已开启自动连播下一条" else "已切换为单条循环播放", Toast.LENGTH_SHORT).show()
    }

    private fun cycleSpeedOrLiveLine() {
        if (isLiveTab()) {
            switchLiveLineWithHud()
            return
        }
        val next = player.cyclePlaybackSpeed()
        updateSpeedLabels()
        showCenterHudToast("⚡ 倍速 ${formatSpeed(next)}", autoHideMs = 1300L)
    }

    private fun switchLiveLineWithHud() {
        val label = player.switchLiveStreamLine()
        if (label != null) {
            updateSpeedLabels()
            updateLiveHud()
            showCenterHudToast("📡 已切换直播线路：$label", autoHideMs = 1800L)
        } else {
            Toast.makeText(this, "当前直播间暂无更多备用线路", Toast.LENGTH_SHORT).show()
        }
    }

    private fun formatSpeed(speed: Float): String =
        if (speed == 1.0f) "1.0x" else if (speed == 2.0f) "2.0x" else "${speed}x"

    private fun updateSpeedLabels() {
        if (isLiveTab()) {
            val line = player.currentLiveLineLabel()
            binding.btnQuickSpeed.text = "📡 切线: $line"
            binding.btnToggleSpeed.text = "📡 直播线路: $line (点击切线)"
        } else {
            val s = formatSpeed(player.playbackSpeed)
            binding.btnQuickSpeed.text = "⚡ $s"
            binding.btnToggleSpeed.text = "⚡ 倍速: $s"
        }
    }

    private fun switchTab(tab: ChannelTab) {
        val wasLive = isLiveTab()
        closeDrawers()
        currentTab = tab
        if (wasLive && !isLiveTab()) {
            engine.stopLiveSession()
        }
        updateSpeedLabels()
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
        if (enabled && isLiveTab()) {
            liveRooms.getOrNull(currentIndex)?.let { engine.attachLiveRoomDanmaku(it.webRid) }
        }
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

    private fun updateAccountLabels() {
        val activeProfile = profileStore.getActiveProfile()
        val displayName = activeProfile?.label?.ifBlank { currentUser.nickname } ?: currentUser.nickname
        binding.btnAccountLogin.text = if (currentUser.isLoggedIn) {
            "👤 账号: ${displayName.ifBlank { "已登录" }}"
        } else {
            "📱 扫码 / 手机登录"
        }
        val count = profileStore.listProfiles().size
        binding.btnFamilyProfiles.text = if (count > 0) {
            "👥 谁在观看？(${if (currentUser.isLoggedIn) displayName.ifBlank { "已登录" } else "访客"} · 共${count}号)"
        } else {
            "👥 谁在观看？(家庭多账号)"
        }
    }

    private fun refreshUserProfile(saveProfile: Boolean = false) {
        lifecycleScope.launch {
            val info = engine.fetchSelfProfile()
            currentUser = info
            if (info.isLoggedIn) {
                val cookie = engine.getCurrentCookies()
                if (cookie.isNotBlank() && (saveProfile || profileStore.listProfiles().none { it.uid == info.uid && info.uid.isNotBlank() })) {
                    profileStore.upsertAndActivate(
                        uid = info.uid,
                        secUid = info.secUid,
                        nickname = info.nickname,
                        cookie = cookie
                    )
                }
            }
            updateAccountLabels()
        }
    }

    private fun switchToFamilyProfile(profileId: String): String? {
        if (profileId == AccountProfileStore.GUEST_ID) {
            profileStore.setActiveProfileId(AccountProfileStore.GUEST_ID)
            engine.clearCookiesAndLogout {
                currentUser = DouyinUserInfo(isLoggedIn = false)
                updateAccountLabels()
                loadCurrentTab(reset = true)
            }
            Toast.makeText(this, "已切换至：访客模式（通用推荐流）", Toast.LENGTH_SHORT).show()
            return "访客模式"
        }
        val profile = profileStore.listProfiles().firstOrNull { it.id == profileId } ?: return null
        profileStore.setActiveProfileId(profile.id)
        engine.injectCookies(profile.cookie)
        currentUser = DouyinUserInfo(
            isLoggedIn = true,
            nickname = profile.nickname,
            uid = profile.uid,
            secUid = profile.secUid
        )
        updateAccountLabels()
        lifecycleScope.launch {
            delay(1600)
            loadCurrentTab(reset = true)
        }
        Toast.makeText(this, "👥 已切换观看成员：${profile.label}", Toast.LENGTH_LONG).show()
        return profile.label
    }

    private fun showFamilyProfileDialog() {
        val profiles = profileStore.listProfiles()
        val activeId = profileStore.getActiveProfileId()
        val logged = engine.hasSessionCookie()

        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        val guestMark = if (!logged || activeId == AccountProfileStore.GUEST_ID) "  ✓ 当前" else ""
        items.add("👤 访客模式（通用推荐流）$guestMark")
        actions.add { switchToFamilyProfile(AccountProfileStore.GUEST_ID) }

        profiles.forEach { p ->
            val mark = if (logged && activeId == p.id) "  ✓ 当前" else ""
            val nickNote = if (p.nickname.isNotBlank() && p.nickname != p.label) " (${p.nickname})" else ""
            items.add("⭐ ${p.label}$nickNote$mark")
            actions.add { switchToFamilyProfile(p.id) }
        }

        items.add("➕ 添加新家庭成员账号（保留现有账号）")
        actions.add {
            profileStore.setActiveProfileId(AccountProfileStore.GUEST_ID)
            engine.clearCookiesAndLogout {
                currentUser = DouyinUserInfo(isLoggedIn = false)
                updateAccountLabels()
                showLoginDialog()
            }
        }

        if (profiles.isNotEmpty()) {
            items.add("🗑️ 管理 / 移除已保存成员")
            actions.add { showManageProfilesDialog() }
        }

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("👥 谁在观看？（一键切换专属推荐算法）")
            .setItems(items.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.invoke()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showManageProfilesDialog() {
        val profiles = profileStore.listProfiles()
        if (profiles.isEmpty()) return
        val labels = profiles.map { "🗑️ 移除：${it.label} (${it.nickname.ifBlank { it.uid }})" }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("选择要移除的家庭成员")
            .setItems(labels) { _, which ->
                val target = profiles[which]
                profileStore.removeProfile(target.id)
                updateAccountLabels()
                Toast.makeText(this, "已移除成员：${target.label}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun loadCurrentTab(reset: Boolean) {
        if (reset) {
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
        updateSpeedLabels()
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
        player.playLiveRoom(room)
        updateSpeedLabels()
        updateLiveHud()
        showChromeTemporarily(4000L)

        if (binding.danmakuView.danmakuEnabled && !lowRamMode && room.webRid.isNotBlank()) {
            engine.attachLiveRoomDanmaku(room.webRid)
        }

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
            val sec = kotlin.math.abs(deltaMs / 1000L)
            val icon = if (deltaMs > 0) "⏩ +${sec}s" else "⏪ -${sec}s"
            showCenterHudToast("$icon   ${DouyinJsonParser.formatTime(target)} / ${DouyinJsonParser.formatTime(dur)}", 1500L)
            binding.progressPlayback.progress = ((target * 1000L) / dur).toInt().coerceIn(0, 1000)
            binding.tvTimeProgress.text = "${DouyinJsonParser.formatTime(target)} / ${DouyinJsonParser.formatTime(dur)}"
        }
    }

    private fun togglePlayPauseWithHud() {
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
    }

    private fun updateVideoHud() {
        val v = videos.getOrNull(currentIndex) ?: return
        val tabTitle = when {
            currentTab == ChannelTab.SEARCH && currentSearchKeyword.isNotBlank() -> "🔍 $currentSearchKeyword"
            currentTab == ChannelTab.CHANNEL -> currentChannelName
            currentTab == ChannelTab.AUTHOR && currentAuthorName.isNotBlank() -> "👤 @$currentAuthorName"
            else -> currentTab.label
        }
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
        binding.tvTimeProgress.text = "🔴 LIVE ${player.currentLiveLineLabel()}"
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
        binding.drawerMenu.alpha = 0f
        binding.drawerMenu.animate().alpha(1f).setDuration(160).start()
        binding.btnTabRecommend.requestFocus()
    }

    private fun openCommentsDrawer() {
        val v = videos.getOrNull(currentIndex) ?: return
        hideQuickBar()
        binding.drawerMenu.visibility = View.GONE
        binding.drawerComments.visibility = View.VISIBLE
        binding.drawerComments.alpha = 0f
        binding.drawerComments.animate().alpha(1f).setDuration(160).start()
        binding.tvCommentsTitle.text = "💬 精选评论 (${DouyinJsonParser.formatCount(v.commentCount)})"
        binding.tvCommentsEmpty.visibility = View.VISIBLE
        binding.tvCommentsEmpty.text = "正在加载评论..."
        binding.listComments.adapter = null

        lifecycleScope.launch {
            val fetched = engine.fetchComments(v.awemeId)
            if (fetched.isEmpty()) {
                binding.tvCommentsEmpty.visibility = View.VISIBLE
                binding.tvCommentsEmpty.text = "暂无评论或需要登录查看"
                return@launch
            }
            binding.tvCommentsEmpty.visibility = View.GONE
            val displayList = fetched.toMutableList()
            val expandedCids = hashSetOf<String>()

            val adapter = object : ArrayAdapter<DouyinComment>(this@MainActivity, R.layout.item_comment, displayList) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_comment, parent, false)
                    val c = displayList[position]
                    val tvAuthor = view.findViewById<TextView>(R.id.tvCommentAuthor)
                    val tvBadge = view.findViewById<TextView>(R.id.tvCommentBadge)
                    val tvDigg = view.findViewById<TextView>(R.id.tvCommentDigg)
                    val tvText = view.findViewById<TextView>(R.id.tvCommentText)
                    val tvReplyHint = view.findViewById<TextView>(R.id.tvCommentReplyHint)

                    val indentPx = if (c.isReply) 38 else 14
                    view.setPadding(indentPx, if (c.isReply) 7 else 11, 14, if (c.isReply) 7 else 11)
                    val ip = if (c.ipLabel.isNotBlank()) " · ${c.ipLabel}" else ""
                    tvAuthor.text = (if (c.isReply) "↳ " else "") + "${c.userName}$ip"
                    tvAuthor.setTextColor(Color.parseColor(if (c.isReply) "#94A3B8" else "#00F2EA"))
                    tvDigg.text = "❤ ${DouyinJsonParser.formatCount(c.diggCount)}"
                    tvText.text = c.text
                    tvText.textSize = if (c.isReply) 14f else 15f

                    if (c.labelText.isNotBlank()) {
                        tvBadge.visibility = View.VISIBLE
                        tvBadge.text = c.labelText
                    } else {
                        tvBadge.visibility = View.GONE
                    }

                    if (!c.isReply && c.replyCount > 0L) {
                        tvReplyHint.visibility = View.VISIBLE
                        tvReplyHint.text = if (c.cid in expandedCids) {
                            "已展开 ${c.replyCount} 条回复"
                        } else {
                            "展开 ${c.replyCount} 条回复 ▾"
                        }
                    } else {
                        tvReplyHint.visibility = View.GONE
                    }
                    return view
                }
            }
            binding.listComments.adapter = adapter
            binding.listComments.setOnItemClickListener { _, _, pos, _ ->
                val item = displayList.getOrNull(pos) ?: return@setOnItemClickListener
                if (item.isReply || item.replyCount <= 0L || item.cid.isBlank() || item.cid in expandedCids) {
                    return@setOnItemClickListener
                }
                expandedCids.add(item.cid)
                Toast.makeText(this@MainActivity, "正在展开回复...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val replies = engine.fetchCommentReplies(v.awemeId, item.cid)
                    if (replies.isNotEmpty()) {
                        val insertPos = displayList.indexOfFirst { it.cid == item.cid }
                        if (insertPos >= 0) {
                            displayList.addAll(insertPos + 1, replies)
                            adapter.notifyDataSetChanged()
                        }
                    } else {
                        Toast.makeText(this@MainActivity, "暂无更多可展开回复", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            binding.listComments.requestFocus()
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

    private fun showAboutOpenSourceDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_about, null)
        val tvVersion = view.findViewById<TextView>(R.id.tvAboutVersion)
        val tvSystemInfo = view.findViewById<TextView>(R.id.tvAboutSystemInfo)
        val ivRepoQr = view.findViewById<ImageView>(R.id.ivRepoQr)
        val btnCheckOta = view.findViewById<Button>(R.id.btnAboutCheckOta)
        val btnClose = view.findViewById<Button>(R.id.btnAboutClose)

        tvVersion.text = "v${BuildConfig.VERSION_NAME} (Code ${BuildConfig.VERSION_CODE}) · 原生大屏 & 平板抖音"
        val ramLabel = if (lowRamMode) "低内存护航模式" else "标准性能模式"
        tvSystemInfo.text = "设备：${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})\n" +
            "运行状态：$ramLabel · 手机伴侣 ${lanServer.getUrl()}"
        ivRepoQr.setImageBitmap(QrBitmapHelper.generateQr(REPO_URL, 360))

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_NoActionBar)
            .setView(view)
            .create()

        btnCheckOta.setOnClickListener {
            dialog.dismiss()
            checkGithubUpdateWithOta()
        }
        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
        btnCheckOta.requestFocus()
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
            profileStore.setActiveProfileId(AccountProfileStore.GUEST_ID)
            engine.clearCookiesAndLogout {
                currentUser = DouyinUserInfo(isLoggedIn = false)
                updateAccountLabels()
            }
            Toast.makeText(this, "已退出当前账号（已保存成员仍可在「谁在观看？」切换）", Toast.LENGTH_LONG).show()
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
                refreshUserProfile(saveProfile = true)
                Toast.makeText(this@MainActivity, "抖音登录成功！已加入「谁在观看？」成员列表", Toast.LENGTH_LONG).show()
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
                    tvQrStatus.text = session.errorMsg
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
                        togglePlayPauseWithHud()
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

    private fun checkGithubUpdateWithOta() {
        Toast.makeText(this, "正在检查最新正式版...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val res = OtaUpdater.fetchLatestRelease()
            res.onFailure { err ->
                Toast.makeText(this@MainActivity, "检查更新失败：${err.message ?: "网络超时"}", Toast.LENGTH_SHORT).show()
            }.onSuccess { release ->
                val curVer = BuildConfig.VERSION_NAME
                val isNewer = OtaVersionHelper.isNewerVersion(release.tagName, curVer)
                if (!isNewer) {
                    Toast.makeText(this@MainActivity, "当前已是最新版本 (v$curVer)", Toast.LENGTH_LONG).show()
                    return@onSuccess
                }
                val notes = release.releaseNotes.take(480).ifBlank { "包含性能优化与新特性更新。" }
                val builder = AlertDialog.Builder(this@MainActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setTitle("🚀 发现新版本 ${release.tagName}（当前 v$curVer）")
                    .setMessage(notes)
                    .setNegativeButton("暂不更新", null)
                if (release.apkDownloadUrl.isNotBlank()) {
                    builder.setPositiveButton("国内镜像一键下载安装") { _, _ ->
                        startOtaDownloadAndInstall(release)
                    }
                } else {
                    builder.setPositiveButton("知道了", null)
                }
                builder.show()
            }
        }
    }

    private fun startOtaDownloadAndInstall(release: OtaReleaseInfo) {
        val statusTv = TextView(this).apply {
            text = "正在连接国内加速节点..."
            setTextColor(Color.WHITE)
            setPadding(40, 28, 40, 28)
            textSize = 15f
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("正在下载 ${release.tagName}")
            .setView(statusTv)
            .setCancelable(false)
            .create()
        dlg.show()

        lifecycleScope.launch {
            val res = OtaUpdater.downloadApkWithMirrors(this@MainActivity, release) { pct, src ->
                runOnUiThread {
                    statusTv.text = "下载节点：$src\n当前进度：$pct%"
                }
            }
            dlg.dismiss()
            res.onFailure { err ->
                Toast.makeText(this@MainActivity, "下载失败：${err.message}", Toast.LENGTH_LONG).show()
            }.onSuccess { apkFile ->
                Toast.makeText(this@MainActivity, "下载完成，正在拉起系统安装器...", Toast.LENGTH_SHORT).show()
                val ok = OtaUpdater.installApk(this@MainActivity, apkFile)
                if (!ok) {
                    Toast.makeText(this@MainActivity, "无法自动拉起安装器，请检查安装未知应用权限", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            engine.trimMemory()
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
        engine.destroy()
    }
}
