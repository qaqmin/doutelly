package com.doutelly.tv.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.doutelly.tv.model.DouyinComment
import com.doutelly.tv.model.DouyinDanmaku
import com.doutelly.tv.model.DouyinJsonParser
import com.doutelly.tv.model.DouyinLiveRoom
import com.doutelly.tv.model.DouyinUserInfo
import com.doutelly.tv.model.DouyinVideo
import com.doutelly.tv.model.QrCodeSession
import com.doutelly.tv.model.QrPollStatus
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class DouyinWebEngine(
    private val context: Context,
    private val mainWebView: WebView,
    private val auxiliaryHost: ViewGroup,
    private val lowRamMode: Boolean = false,
    private val onPassiveFeedCaptured: (List<DouyinVideo>) -> Unit,
    private val onPassiveLiveCaptured: (List<DouyinLiveRoom>) -> Unit,
    private val onLiveDanmakuReceived: (String) -> Unit,
    private val onEngineStatusChanged: (String) -> Unit
) {
    companion object {
        private const val TAG = "DouyinEngine"
        private const val PREFS_NAME = "doutelly_auth"
        private const val KEY_SAVED_COOKIE = "saved_cookie"
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val BLOCKED_EXTENSIONS = listOf(
            ".mp4", ".m3u8", ".ts", ".flv", ".m4s", ".webm", ".mp3", ".aac",
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".avif", ".heic", ".ico", ".svg",
            ".woff", ".woff2", ".ttf", ".otf", ".eot", ".bytenn", ".wasm"
        )
        private val BLOCKED_HOSTS = listOf(
            "douyinvod.com", "douyinpic.com", "byteimg.com", "pstatp.com",
            "snssdk.com/video", "zjcdn.com", "bytevcloud.com", "byteeffecttos.com",
            "mon.zijieapi.com", "mcs.zijieapi.com", "log.snssdk.com", "p-pc-weboff.byteimg.com",
            "pull-flv", "pull-hls", "pull-l3", "pull-f5", "pull-hs"
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val reqCounter = AtomicInteger(1)
    private val pendingRequests = ConcurrentHashMap<Int, CompletableDeferred<String>>()

    @Volatile
    var isEngineReady: Boolean = false
        private set

    @Volatile
    var isLiveEngineReady: Boolean = false
        private set

    @Volatile
    private var liveReadyDeferred: CompletableDeferred<Boolean>? = null

    @Volatile
    private var ssoQrDeferred: CompletableDeferred<QrCodeSession>? = null
    @Volatile
    private var searchDeferred: CompletableDeferred<List<DouyinVideo>>? = null

    @Volatile
    private var lastCapturedStatus: String = "引擎初始化中..."

    @Volatile
    private var currentLiveWebRid: String = ""

    private var searchWebView: WebView? = null
    private var liveWebView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun init() {
        restoreSavedCookies()
        setupWebView(mainWebView, mode = 0)
        loadDouyinHome()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun obtainSearchWebView(): WebView {
        searchWebView?.let { return it }
        val wv = createAuxiliaryWebView()
        setupWebView(wv, mode = 1)
        searchWebView = wv
        Log.i(TAG, "Lazy-created searchWebView")
        return wv
    }

    private fun releaseSearchWebView() {
        mainHandler.post {
            val wv = searchWebView ?: return@post
            searchWebView = null
            destroyAuxiliaryWebView(wv, "searchWebView")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun obtainLiveWebView(): WebView {
        liveWebView?.let { return it }
        val wv = createAuxiliaryWebView()
        setupWebView(wv, mode = 2)
        liveWebView = wv
        Log.i(TAG, "Lazy-created liveWebView")
        return wv
    }

    private fun releaseLiveWebView() {
        mainHandler.post {
            val wv = liveWebView ?: return@post
            liveWebView = null
            destroyAuxiliaryWebView(wv, "liveWebView")
        }
    }

    private fun createAuxiliaryWebView(): WebView {
        return WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(1, 1)
            alpha = 0f
            isFocusable = false
            isFocusableInTouchMode = false
            visibility = View.INVISIBLE
            auxiliaryHost.addView(this)
        }
    }

    private fun destroyAuxiliaryWebView(wv: WebView, name: String) {
        try {
            wv.stopLoading()
            wv.loadUrl("about:blank")
            wv.onPause()
            wv.clearHistory()
            wv.clearCache(false)
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
            Log.i(TAG, "Destroyed $name to reclaim RAM")
        } catch (e: Exception) {
            Log.w(TAG, "Error destroying $name: ${e.message}")
        }
    }

    fun trimMemory() {
        mainHandler.post {
            try {
                if (searchDeferred == null) {
                    searchWebView?.let {
                        searchWebView = null
                        destroyAuxiliaryWebView(it, "idle-searchWebView")
                    }
                }
                if (currentLiveWebRid.isBlank() && !isLiveEngineReady) {
                    liveWebView?.let {
                        liveWebView = null
                        destroyAuxiliaryWebView(it, "idle-liveWebView")
                    }
                }
                mainWebView.clearCache(false)
            } catch (_: Exception) {}
        }
    }

    fun destroy() {
        mainHandler.post {
            searchWebView?.let {
                searchWebView = null
                destroyAuxiliaryWebView(it, "searchWebView")
            }
            liveWebView?.let {
                liveWebView = null
                destroyAuxiliaryWebView(it, "liveWebView")
            }
            try {
                mainWebView.stopLoading()
                mainWebView.destroy()
            } catch (_: Exception) {}
        }
    }

    fun getStatusSummary(): String = lastCapturedStatus

    fun hasSessionCookie(): Boolean {
        val cookie = CookieManager.getInstance().getCookie("https://www.douyin.com").orEmpty()
        return cookie.contains("sessionid=") || cookie.contains("sid_tt=") || cookie.contains("sessionid_ss=")
    }

    fun getCurrentCookies(): String {
        return CookieManager.getInstance().getCookie("https://www.douyin.com").orEmpty()
    }

    fun injectCookies(rawCookie: String) {
        val cleaned = rawCookie.trim().replace("\r", "").replace("\n", "")
        if (cleaned.isBlank()) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_SAVED_COOKIE, cleaned).apply()

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.removeAllCookies {
            val domains = listOf("https://www.douyin.com", "https://sso.douyin.com", "https://live.douyin.com", "https://douyin.com")
            cleaned.split(";").forEach { part ->
                val kv = part.trim()
                if (kv.contains("=")) {
                    domains.forEach { domain ->
                        cm.setCookie(domain, "$kv; Path=/; Domain=.douyin.com")
                    }
                }
            }
            cm.flush()
            cachedPassiveQr = null
            cachedPassiveQrTimeMs = 0L
            Log.i(TAG, "Injected cookie string (len=${cleaned.length}), reloading engine")
            loadDouyinHome()
        }
    }

    fun clearCookiesAndLogout(onCleared: (() -> Unit)? = null) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_SAVED_COOKIE).apply()
        cachedPassiveQr = null
        cachedPassiveQrTimeMs = 0L
        val cm = CookieManager.getInstance()
        cm.removeAllCookies {
            cm.flush()
            loadDouyinHome()
            onCleared?.let { mainHandler.post(it) }
        }
    }

    fun loadDouyinHome() {
        mainHandler.post {
            isEngineReady = false
            updateStatus("正在预热抖音签名环境...")
            mainWebView.loadUrl("https://www.douyin.com/?recommend=1")
        }
    }

    private fun restoreSavedCookies() {
        val saved = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SAVED_COOKIE, null)
        if (!saved.isNullOrBlank()) {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            saved.split(";").forEach { part ->
                val kv = part.trim()
                if (kv.contains("=")) {
                    cm.setCookie("https://www.douyin.com", "$kv; Path=/; Domain=.douyin.com")
                    cm.setCookie("https://sso.douyin.com", "$kv; Path=/; Domain=.douyin.com")
                    cm.setCookie("https://live.douyin.com", "$kv; Path=/; Domain=.douyin.com")
                }
            }
            cm.flush()
        }
    }

    /**
     * mode: 0 = mainWebView (www.douyin.com), 1 = ssoWebView, 2 = liveWebView (live.douyin.com)
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(wv: WebView, mode: Int) {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            userAgentString = DESKTOP_UA
            blockNetworkImage = true
            loadsImagesAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
        }

        when (mode) {
            0 -> {
                wv.addJavascriptInterface(MainJsBridge(), "DouyinNative")
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        Log.i(TAG, "MainWebView onPageStarted: $url")
                        view?.evaluateJavascript(POLYFILL_AND_HOOK_JS, null)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        Log.i(TAG, "MainWebView onPageFinished: $url")
                        view?.evaluateJavascript(POLYFILL_AND_HOOK_JS, null)
                        if (url?.contains("douyin.com") == true && !isEngineReady) {
                            isEngineReady = true
                            val logged = if (hasSessionCookie()) "已登录" else "游客模式"
                            updateStatus("签名引擎就绪 ($logged)")
                        }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? = filterHeavyRequest(request)
                }
                wv.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                        if (msg != null && !msg.message().contains("chrome-extension://") && (msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR || msg.message().contains("[DT]"))) {
                            Log.d(TAG, "WV Console [${msg.messageLevel()}]: ${msg.message()}")
                        }
                        return true
                    }
                }
            }
            1 -> {
                wv.addJavascriptInterface(SsoJsBridge(), "SsoNative")
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        if (url != null && url.contains("/search/")) {
                            Log.i(TAG, "SearchWebView onPageStarted: $url")
                            view?.evaluateJavascript(SEARCH_HOOK_JS, null)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (url != null && url.contains("/search/")) {
                            Log.i(TAG, "SearchWebView onPageFinished: $url")
                            view?.evaluateJavascript(SEARCH_HOOK_JS, null)
                        }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? = filterHeavyRequest(request)
                }
                wv.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                        if (msg != null && msg.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            Log.d(TAG, "SearchWV Console [ERROR]: ${msg.message()}")
                        }
                        return true
                    }
                }
            }
            2 -> {
                wv.addJavascriptInterface(LiveJsBridge(), "LiveNative")
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        if (url != null && url != "about:blank") {
                            Log.i(TAG, "LiveWebView onPageStarted: $url")
                            view?.evaluateJavascript(LIVE_POLYFILL_AND_HOOK_JS, null)
                        }
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (url != null && url.contains("live.douyin.com")) {
                            Log.i(TAG, "LiveWebView onPageFinished: $url")
                            view?.evaluateJavascript(LIVE_POLYFILL_AND_HOOK_JS, null)
                            isLiveEngineReady = true
                            liveReadyDeferred?.complete(true)
                            liveReadyDeferred = null
                            if (currentLiveWebRid.isNotBlank() && url.contains(currentLiveWebRid)) {
                                view?.evaluateJavascript(LIVE_DANMAKU_OBSERVER_JS, null)
                            }
                        }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? = filterHeavyRequest(request)
                }
                wv.webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                        if (msg != null && msg.message().contains("[DT-LIVE]")) {
                            Log.i(TAG, "LiveWV: ${msg.message()}")
                        }
                        return true
                    }
                }
            }
        }
    }

    private fun filterHeavyRequest(request: WebResourceRequest?): WebResourceResponse? {
        val u = request?.url?.toString() ?: return null
        val lower = u.lowercase()
        if (lower.contains("/aweme/v1/") ||
            lower.contains("/webcast/") ||
            lower.contains("passport") ||
            lower.contains("sso.douyin.com") ||
            lower.contains("ttwid") ||
            lower.contains("secsdk") ||
            lower.contains("bdms") ||
            lower.contains("webmssdk") ||
            lower.endsWith(".js") ||
            lower.contains(".js?")
        ) {
            return null
        }
        if (BLOCKED_HOSTS.any { lower.contains(it) } ||
            BLOCKED_EXTENSIONS.any { ext ->
                val path = lower.substringBefore("?")
                path.endsWith(ext)
            }
        ) {
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        return null
    }

    private fun handleSsoQrPageText(rawQuoted: String?) {
        if (rawQuoted.isNullOrBlank() || rawQuoted == "null") return
        val unquoted = try {
            JSONObject("{\"v\":$rawQuoted}").getString("v").trim()
        } catch (_: Exception) {
            rawQuoted.trim('"')
        }
        Log.i(TAG, "SSO QR page text len=${unquoted.length}, preview=${unquoted.take(180)}")
        if (!unquoted.startsWith("{")) return
        val deferred = ssoQrDeferred ?: return
        try {
            val root = JsonParser.parseString(unquoted).asJsonObject
            val data = root.getAsJsonObject("data")
            val token = data?.get("token")?.asString.orEmpty()
            val qrUrl = data?.get("qrcode_index_url")?.asString.orEmpty()
            val qrBase64 = data?.get("qrcode")?.asString.orEmpty()
            if (token.isNotBlank() && (qrUrl.isNotBlank() || qrBase64.isNotBlank())) {
                ssoQrDeferred = null
                deferred.complete(QrCodeSession(ok = true, token = token, qrUrl = qrUrl, qrBase64 = qrBase64))
            } else {
                val desc = data?.get("description")?.asString
                    ?: root.get("description")?.asString
                    ?: "获取二维码失败(${unquoted.take(80)})"
                ssoQrDeferred = null
                deferred.complete(QrCodeSession(ok = false, errorMsg = desc))
            }
        } catch (e: Exception) {
            ssoQrDeferred = null
            deferred.complete(QrCodeSession(ok = false, errorMsg = "解析二维码失败: ${e.message}"))
        }
    }

    @Volatile
    private var activeQrBase: String = "passive"
    @Volatile
    private var lastPassivePollBody: String = ""
    @Volatile
    private var cachedPassiveQr: QrCodeSession? = null
    @Volatile
    private var cachedPassiveQrTimeMs: Long = 0L

    @Volatile
    var onQrSessionUpdated: ((QrCodeSession) -> Unit)? = null
    @Volatile
    var onQrPollStatusUpdated: ((QrPollStatus) -> Unit)? = null

    fun getFreshCachedQr(minRemainingMs: Long = 22_000L): QrCodeSession? {
        val cached = cachedPassiveQr ?: return null
        if (!cached.ok) return null
        val now = System.currentTimeMillis()
        val exp = if (cached.expireTimeMs > 0L) cached.expireTimeMs else (cachedPassiveQrTimeMs + 58_000L)
        return if (exp - now >= minRemainingMs) cached else null
    }

    /**
     * Pure official WebView QR login: NEVER calls forged /passport/web/get_qrcode XHR (eliminates 4031 risk control).
     * Relies strictly on Douyin official page SDK + live auto-rotation push from get_qrcode / check_qrconnect.
     */
    suspend fun startQrLogin(forceRefresh: Boolean = false): QrCodeSession {
        lastPassivePollBody = ""
        if (!forceRefresh) {
            val fresh = getFreshCachedQr(minRemainingMs = 25_000L)
            if (fresh != null) {
                val remSec = ((fresh.expireTimeMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(1L)
                Log.i(TAG, "Using fresh official QR token=${fresh.token.take(10)} remaining=${remSec}s")
                activeQrBase = "passive"
                return fresh
            }
        } else {
            cachedPassiveQr = null
            cachedPassiveQrTimeMs = 0L
        }

        val passiveDeferred = CompletableDeferred<QrCodeSession>()
        ssoQrDeferred = passiveDeferred
        triggerOfficialQrRefresh(forceToggle = forceRefresh)

        val passiveRes = withTimeoutOrNull(14_000) { passiveDeferred.await() }
        ssoQrDeferred = null
        if (passiveRes != null && passiveRes.ok) {
            activeQrBase = "passive"
            return passiveRes
        }

        val reloadDeferred = CompletableDeferred<QrCodeSession>()
        ssoQrDeferred = reloadDeferred
        mainHandler.post {
            Log.i(TAG, "Reloading official jingxuan page to mount clean QR modal")
            mainWebView.loadUrl("https://www.douyin.com/jingxuan")
        }
        val reloadRes = withTimeoutOrNull(16_000) { reloadDeferred.await() }
        ssoQrDeferred = null
        if (reloadRes != null && reloadRes.ok) {
            activeQrBase = "passive"
            return reloadRes
        }
        return QrCodeSession(ok = false, errorMsg = "官方登录弹窗加载超时，请稍等几秒后重试或使用右侧手机短信登录")
    }

    private fun triggerOfficialQrRefresh(forceToggle: Boolean) {
        mainHandler.post {
            val toggleLiteral = if (forceToggle) "true" else "false"
            val js = """
                (function() {
                    function findElByText(texts) {
                        var nodes = Array.from(document.querySelectorAll('div,span,li,button,a,p'));
                        return nodes.find(function(el) {
                            var t = (el.innerText || '').trim();
                            return texts.indexOf(t) !== -1 && el.children.length === 0;
                        });
                    }
                    function ensureQrModal(toggle) {
                        var refreshBtn = findElByText(['刷新二维码', '点击刷新', '刷新', '二维码已失效']);
                        if (refreshBtn) { try { refreshBtn.click(); } catch(e) {} return 'clicked_refresh'; }
                        var qrTab = findElByText(['扫码登录']);
                        if (qrTab) {
                            if (toggle) {
                                var smsTab = findElByText(['验证码登录', '密码登录']);
                                if (smsTab) {
                                    try { smsTab.click(); } catch(e) {}
                                    setTimeout(function() {
                                        var q2 = findElByText(['扫码登录']);
                                        if (q2) { try { q2.click(); } catch(e) {} }
                                    }, 350);
                                    return 'toggled_qr_tab';
                                }
                            }
                            try { qrTab.click(); } catch(e) {}
                            return 'clicked_qr_tab';
                        }
                        var loginBtn = document.querySelector('[data-e2e="login-button"]')
                            || document.querySelector('#login-pannel button')
                            || Array.from(document.querySelectorAll('button,a,div')).find(function(el) {
                                var t = (el.innerText || '').trim();
                                return t === '登录' && el.offsetWidth > 0 && el.offsetWidth < 200;
                            });
                        if (loginBtn) { try { loginBtn.click(); } catch(e) {} return 'clicked_login'; }
                        return 'not_found';
                    }
                    var r = ensureQrModal($toggleLiteral);
                    var tries = 0;
                    var timer = setInterval(function() {
                        tries++;
                        var st = ensureQrModal(false);
                        if (st === 'clicked_refresh' || st === 'clicked_qr_tab' || tries >= 10) {
                            clearInterval(timer);
                        }
                    }, 800);
                    return r;
                })();
            """.trimIndent()
            mainWebView.evaluateJavascript(js) { res ->
                Log.i(TAG, "triggerOfficialQrRefresh(force=$forceToggle) -> $res")
            }
        }
    }

    /**
     * Automated SMS login Step 1: Switch official Douyin login modal to 验证码登录, fill phone, click 获取验证码.
     */
    fun triggerSmsSend(phone: String, callback: (Boolean, String) -> Unit) {
        val clean = phone.filter { it.isDigit() }
        if (clean.length != 11) {
            callback(false, "请输入 11 位中国大陆手机号")
            return
        }
        mainHandler.post {
            val quotedPhone = JSONObject.quote(clean)
            val js = """
                (function() {
                    function setNativeVal(el, val) {
                        var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                        setter.call(el, val);
                        el.dispatchEvent(new Event('input', { bubbles: true }));
                        el.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    function findByText(texts) {
                        return Array.from(document.querySelectorAll('div,span,li,button,a')).find(function(el) {
                            var t = (el.innerText || '').trim();
                            return texts.indexOf(t) !== -1 && el.children.length === 0;
                        });
                    }
                    var loginBtn = document.querySelector('[data-e2e="login-button"]') || findByText(['登录']);
                    if (loginBtn && !findByText(['验证码登录', '扫码登录'])) { try { loginBtn.click(); } catch(e) {} }
                    setTimeout(function() {
                        var smsTab = findByText(['验证码登录']);
                        if (smsTab) { try { smsTab.click(); } catch(e) {} }
                        setTimeout(function() {
                            var phoneInput = document.querySelector('input[placeholder*="手机号"]')
                                || document.querySelector('input[type="tel"]')
                                || document.querySelector('input[name*="mobile"]');
                            if (!phoneInput) return;
                            phoneInput.focus();
                            setNativeVal(phoneInput, $quotedPhone);
                            var agree = document.querySelector('input[type="checkbox"]');
                            if (agree && !agree.checked) { try { agree.click(); } catch(e) {} }
                            setTimeout(function() {
                                var sendBtn = findByText(['获取验证码', '重新获取']);
                                if (sendBtn) { try { sendBtn.click(); } catch(e) {} }
                            }, 350);
                        }, 450);
                    }, 300);
                    return 'sms_triggered';
                })();
            """.trimIndent()
            mainWebView.evaluateJavascript(js) { res ->
                Log.i(TAG, "triggerSmsSend -> $res")
                callback(true, "已向 $clean 发送验证码请求，请查收抖音官方短信")
            }
        }
    }

    /**
     * Automated SMS login Step 2: Fill 6-digit SMS code into official Douyin login modal and click 登录.
     */
    fun triggerSmsVerify(code: String, callback: (Boolean, String) -> Unit) {
        val clean = code.filter { it.isDigit() }
        if (clean.length < 4) {
            callback(false, "请输入正确的短信验证码")
            return
        }
        mainHandler.post {
            val quotedCode = JSONObject.quote(clean)
            val js = """
                (function() {
                    function setNativeVal(el, val) {
                        var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                        setter.call(el, val);
                        el.dispatchEvent(new Event('input', { bubbles: true }));
                        el.dispatchEvent(new Event('change', { bubbles: true }));
                    }
                    var codeInput = document.querySelector('input[placeholder*="验证码"]')
                        || Array.from(document.querySelectorAll('input')).find(function(i) {
                            return (i.placeholder || '').indexOf('验证码') !== -1;
                        });
                    if (!codeInput) return 'no_code_input';
                    codeInput.focus();
                    setNativeVal(codeInput, $quotedCode);
                    setTimeout(function() {
                        var submit = Array.from(document.querySelectorAll('button,div')).find(function(el) {
                            var t = (el.innerText || '').trim();
                            return (t === '登录/注册' || t === '登录') && el.offsetWidth > 80;
                        });
                        if (submit) { try { submit.click(); } catch(e) {} }
                    }, 300);
                    return 'sms_submitted';
                })();
            """.trimIndent()
            mainWebView.evaluateJavascript(js) { res ->
                Log.i(TAG, "triggerSmsVerify -> $res")
                if (res?.contains("no_code_input") == true) {
                    callback(false, "未找到验证码输入框，请先点击发送验证码")
                } else {
                    callback(true, "已提交验证码，正在自动同步登录态...")
                }
            }
        }
    }

    suspend fun pollQrLogin(token: String): QrPollStatus {
        if (hasSessionCookie()) {
            CookieManager.getInstance().flush()
            val fullCookie = getCurrentCookies()
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_SAVED_COOKIE, fullCookie).apply()
            return QrPollStatus("3", message = "登录成功！正在同步账号...")
        }
        val body = lastPassivePollBody
        if (body.trimStart().startsWith("{")) {
            try {
                val data = JsonParser.parseString(body).asJsonObject.getAsJsonObject("data")
                val st = data?.get("status")?.asString.orEmpty()
                return when (st) {
                    "2", "scanned" -> QrPollStatus("2", message = "已扫码，请在手机上点击确认登录")
                    "3", "confirmed" -> {
                        CookieManager.getInstance().flush()
                        val fullCookie = getCurrentCookies()
                        if (fullCookie.contains("sessionid=") || fullCookie.contains("sid_tt=")) {
                            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                                .edit().putString(KEY_SAVED_COOKIE, fullCookie).apply()
                        }
                        QrPollStatus("3", message = "登录成功！正在同步账号...")
                    }
                    "4", "refused" -> QrPollStatus("4", message = "手机端已取消登录")
                    "5", "expired" -> QrPollStatus("5", message = "二维码已过期，正在自动换码...")
                    else -> QrPollStatus("1", message = "请用手机抖音 App 扫码登录")
                }
            } catch (_: Exception) {}
        }
        return QrPollStatus("1", message = "请用手机抖音 App 扫码登录")
    }

    suspend fun fetchRecommendFeed(count: Int = 12): List<DouyinVideo> {
        val url = "/aweme/v1/web/tab/feed/?device_platform=webapp&aid=6383&channel=channel_pc_web&tag_id=&share_aweme_id=&live_insert_type=&count=$count&refresh_index=1&video_type_select=1&aweme_pc_rec_raw_data=%7B%22is_client%22%3Afalse%7D&globalwid=&pc_client_type=1&version_code=170400&version_name=17.4.0&cookie_enabled=true&screen_width=1920&screen_height=1080&browser_language=zh-CN&browser_platform=Win32&browser_name=Chrome&browser_version=131.0.0.0&browser_online=true"
        val raw = callSignedApi(url)
        Log.i(TAG, "fetchRecommendFeed len=${raw.length} preview=${raw.take(120)}")
        return DouyinJsonParser.parseFeedVideos(raw)
    }

    suspend fun fetchChannelFeed(tagId: String, count: Int = 12): List<DouyinVideo> {
        val url = "/aweme/v1/web/channel/feed/?device_platform=webapp&aid=6383&channel=channel_pc_web&tag_id=$tagId&count=$count&refresh_index=1&video_type_select=1&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        val list = DouyinJsonParser.parseFeedVideos(raw)
        Log.i(TAG, "fetchChannelFeed(tag=$tagId) len=${raw.length} parsed=${list.size} preview=${raw.take(120)}")
        return list
    }

    suspend fun fetchVideoDetail(awemeId: String): DouyinVideo? {
        val url = "/aweme/v1/web/aweme/detail/?device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=$awemeId&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        val list = DouyinJsonParser.parseFeedVideos(raw)
        Log.i(TAG, "fetchVideoDetail($awemeId) len=${raw.length} parsed=${list.size} preview=${raw.take(120)}")
        return list.firstOrNull()
    }

    suspend fun resolveShareTextToVideo(shareText: String): Pair<DouyinVideo?, String> {
        var awemeId = DouyinJsonParser.extractDirectAwemeId(shareText)
        if (awemeId.isBlank()) {
            val urlMatch = DouyinJsonParser.extractFirstHttpUrl(shareText)
            if (urlMatch.isNotBlank()) {
                val resolvedUrl = withContext(Dispatchers.IO) {
                    try {
                        val client = okhttp3.OkHttpClient.Builder()
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                            .readTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
                            .build()
                        val req = okhttp3.Request.Builder()
                            .url(urlMatch)
                            .header("User-Agent", DESKTOP_UA)
                            .build()
                        client.newCall(req).execute().use { resp ->
                            resp.request.url.toString()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Short link resolve err: ${e.message}")
                        urlMatch
                    }
                }
                Log.i(TAG, "Resolved share URL: $urlMatch -> $resolvedUrl")
                awemeId = DouyinJsonParser.extractDirectAwemeId(resolvedUrl)
            }
        }
        if (awemeId.isBlank()) {
            return null to "未识别到有效的抖音视频链接或视频 ID"
        }
        val video = fetchVideoDetail(awemeId)
        return if (video != null) {
            video to "已解析 @${video.authorName} 的视频，正在电视播放！"
        } else {
            null to "解析视频 $awemeId 失败，请确认链接有效"
        }
    }

    suspend fun fetchFollowFeed(cursor: Long = 0L): List<DouyinVideo> {
        val url = "/aweme/v1/web/follow/feed/?device_platform=webapp&aid=6383&channel=channel_pc_web&cursor=$cursor&level=1&count=15&pull_type=0&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        Log.i(TAG, "fetchFollowFeed len=${raw.length} preview=${raw.take(120)}")
        return DouyinJsonParser.parseFeedVideos(raw)
    }

    suspend fun fetchUserLikes(secUid: String, maxCursor: Long = 0L): List<DouyinVideo> {
        val enc = URLEncoder.encode(secUid, "UTF-8")
        val url = "/aweme/v1/web/aweme/favorite/?device_platform=webapp&aid=6383&channel=channel_pc_web&sec_user_id=$enc&max_cursor=$maxCursor&count=18&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        Log.i(TAG, "fetchUserLikes len=${raw.length} preview=${raw.take(120)}")
        return DouyinJsonParser.parseFeedVideos(raw)
    }

    suspend fun fetchUserCollections(cursor: Long = 0L): List<DouyinVideo> {
        val url = "/aweme/v1/web/aweme/listcollection/?device_platform=webapp&aid=6383&channel=channel_pc_web&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedPostApi(url, "count=18&cursor=$cursor")
        val list = DouyinJsonParser.parseFeedVideos(raw)
        Log.i(TAG, "fetchUserCollections len=${raw.length} parsed=${list.size} preview=${raw.take(120)}")
        return list
    }

    suspend fun fetchWatchHistory(maxCursor: Long = 0L): List<DouyinVideo> {
        val url = "/aweme/v1/web/history/read/?device_platform=webapp&aid=6383&channel=channel_pc_web&max_cursor=$maxCursor&count=18&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        val list = DouyinJsonParser.parseFeedVideos(raw)
        Log.i(TAG, "fetchWatchHistory len=${raw.length} parsed=${list.size} preview=${raw.take(120)}")
        return list
    }

    suspend fun fetchAuthorVideos(secUid: String, maxCursor: Long = 0L): List<DouyinVideo> {
        val enc = URLEncoder.encode(secUid, "UTF-8")
        val url = "/aweme/v1/web/aweme/post/?device_platform=webapp&aid=6383&channel=channel_pc_web&sec_user_id=$enc&max_cursor=$maxCursor&count=18&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        val list = DouyinJsonParser.parseFeedVideos(raw)
        Log.i(TAG, "fetchAuthorVideos($secUid) len=${raw.length} parsed=${list.size} preview=${raw.take(120)}")
        return list
    }

    suspend fun searchVideos(keyword: String, offset: Int = 0): List<DouyinVideo> {
        val enc = URLEncoder.encode(keyword, "UTF-8")
        val def = CompletableDeferred<List<DouyinVideo>>()
        searchDeferred = def
        val searchPageUrl = "https://www.douyin.com/search/$enc?type=video"
        mainHandler.post {
            Log.i(TAG, "Loading official search page: $searchPageUrl")
            obtainSearchWebView().loadUrl(searchPageUrl)
        }
        val list = withTimeoutOrNull(18_000) { def.await() } ?: emptyList()
        searchDeferred = null
        releaseSearchWebView()
        Log.i(TAG, "searchVideos($keyword) captured=${list.size}")
        return list
    }

    suspend fun fetchComments(awemeId: String): List<DouyinComment> {
        val url = "/aweme/v1/web/comment/list/?device_platform=webapp&aid=6383&channel=channel_pc_web&aweme_id=$awemeId&cursor=0&count=20&item_type=0&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        Log.i(TAG, "fetchComments($awemeId) len=${raw.length}")
        return DouyinJsonParser.parseComments(raw)
    }

    suspend fun fetchCommentReplies(awemeId: String, commentId: String): List<DouyinComment> {
        val url = "/aweme/v1/web/comment/list/reply/?device_platform=webapp&aid=6383&channel=channel_pc_web&item_id=$awemeId&comment_id=$commentId&cursor=0&count=10&item_type=0&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        Log.i(TAG, "fetchCommentReplies($awemeId, $commentId) len=${raw.length}")
        return DouyinJsonParser.parseComments(raw, asReplies = true)
    }

    suspend fun fetchDanmaku(awemeId: String, durationMs: Long): List<DouyinDanmaku> {
        val endMs = if (durationMs > 0L) durationMs else 60_000L
        val url = "/aweme/v1/web/danmaku/get_v2/?device_platform=webapp&aid=6383&channel=channel_pc_web&item_id=$awemeId&start_time=0&end_time=$endMs&duration=$endMs&pc_client_type=1&version_code=170400&version_name=17.4.0"
        val raw = callSignedApi(url)
        val list = DouyinJsonParser.parseDanmakuList(raw)
        Log.i(TAG, "fetchDanmaku($awemeId) len=${raw.length} parsed=${list.size} preview=${raw.take(180)}")
        return list
    }

    // ==================== LIVE APIs ====================

    suspend fun ensureLiveEngineReady(): Boolean {
        if (isLiveEngineReady && liveWebView != null) return true
        val def = CompletableDeferred<Boolean>()
        liveReadyDeferred = def
        mainHandler.post {
            currentLiveWebRid = ""
            updateStatus("正在预热抖音直播引擎...")
            obtainLiveWebView().loadUrl("https://live.douyin.com/")
        }
        val ok = withTimeoutOrNull(25_000) { def.await() } ?: isLiveEngineReady
        liveReadyDeferred = null
        // Allow brief settle time in case live.douyin.com performs an initial ttwid redirect
        kotlinx.coroutines.delay(1800)
        return ok
    }

    suspend fun fetchHotLiveRooms(offset: Int = 0): List<DouyinLiveRoom> {
        ensureLiveEngineReady()
        // Fetch multiple top Douyin live partitions and rank strictly by real viewer count descending!
        val targets = if (offset == 0) {
            listOf(
                Triple("103", 4, "游戏"),
                Triple("1010045", 1, "王者荣耀"),
                Triple("1010014", 1, "英雄联盟"),
                Triple("102", 4, "音乐"),
                Triple("101", 4, "聊天")
            )
        } else {
            listOf(
                Triple("1010032", 1, "和平精英"),
                Triple("107", 4, "生活"),
                Triple("105", 4, "舞蹈"),
                Triple("108", 4, "运动")
            )
        }
        val allRooms = mutableListOf<DouyinLiveRoom>()
        for ((partId, partType, name) in targets) {
            val url = "/webcast/web/partition/detail/room/v2/?aid=6383&app_name=douyin_web&live_id=1&device_platform=web&language=zh-CN&enter_from=web_homepage_hot&cookie_enabled=true&screen_width=1920&screen_height=1080&browser_language=zh-CN&browser_platform=Win32&browser_name=Chrome&browser_version=131.0.0.0&count=25&offset=0&partition=$partId&partition_type=$partType&req_from=2"
            var raw = callLiveSignedApi(url)
            if (raw.isBlank() && allRooms.isEmpty()) {
                kotlinx.coroutines.delay(2500)
                raw = callLiveSignedApi(url)
            }
            val parsed = DouyinJsonParser.parseLiveRooms(raw)
            Log.i(TAG, "fetchHotLive($name/$partId) len=${raw.length} parsed=${parsed.size}")
            allRooms.addAll(parsed)
        }
        val deduped = allRooms.distinctBy { it.roomId.ifBlank { it.webRid } }
        val popular = deduped.filter { it.userCount >= 50L }
        val ranked = (if (popular.size >= 5) popular else deduped)
            .sortedByDescending { it.userCount }
        ranked.take(5).forEachIndexed { idx, r ->
            Log.i(TAG, "TopLive#$idx: @${r.anchorName} viewers=${r.userCount}(${r.userCountStr}) title=${r.title} flv=${r.flvUrls.keys} hls=${r.hlsUrls.keys}")
        }
        return ranked
    }

    suspend fun fetchFollowLiveRooms(): List<DouyinLiveRoom> {
        ensureLiveEngineReady()
        val url = "/webcast/web/feed/follow/?aid=6383&app_name=douyin_web&live_id=1&device_platform=web&language=zh-CN&scene=aweme_pc_follow_top"
        val raw = callLiveSignedApi(url)
        val rooms = DouyinJsonParser.parseLiveRooms(raw)
        Log.i(TAG, "fetchFollowLiveRooms len=${raw.length} parsed=${rooms.size} preview=${raw.take(180)}")
        return rooms
    }

    fun attachLiveRoomDanmaku(webRid: String) {
        if (webRid.isBlank() || lowRamMode) return
        currentLiveWebRid = webRid
        mainHandler.post {
            Log.i(TAG, "Attaching live room danmaku bridge: https://live.douyin.com/$webRid")
            obtainLiveWebView().loadUrl("https://live.douyin.com/$webRid")
        }
    }

    fun stopLiveSession() {
        currentLiveWebRid = ""
        isLiveEngineReady = false
        releaseLiveWebView()
    }

    suspend fun fetchSelfProfile(): DouyinUserInfo {
        if (!hasSessionCookie()) return DouyinUserInfo(isLoggedIn = false)
        val raw = callSignedApi("/aweme/v1/web/user/profile/self/?device_platform=webapp&aid=6383&channel=channel_pc_web")
        Log.i(TAG, "fetchSelfProfile len=${raw.length} preview=${raw.take(120)}")
        return try {
            val root = JsonParser.parseString(raw).asJsonObject
            val user = root.getAsJsonObject("user")
            if (user != null && !user.get("uid")?.asString.isNullOrBlank()) {
                DouyinUserInfo(
                    isLoggedIn = true,
                    nickname = user.get("nickname")?.asString.orEmpty(),
                    uid = user.get("uid")?.asString.orEmpty(),
                    secUid = user.get("sec_uid")?.asString.orEmpty(),
                    uniqueId = user.get("unique_id")?.asString.orEmpty()
                )
            } else {
                DouyinUserInfo(isLoggedIn = hasSessionCookie(), nickname = "已登录用户")
            }
        } catch (_: Exception) {
            DouyinUserInfo(isLoggedIn = hasSessionCookie(), nickname = "已登录用户")
        }
    }

    suspend fun callSignedApi(relativeOrFullUrl: String): String = withContext(Dispatchers.Main) {
        val reqId = reqCounter.getAndIncrement()
        val deferred = CompletableDeferred<String>()
        pendingRequests[reqId] = deferred
        val js = "window.__dtCall && window.__dtCall($reqId, ${JSONObject.quote(relativeOrFullUrl)});"
        mainWebView.evaluateJavascript(js, null)
        val result = withTimeoutOrNull(14_000) { deferred.await() } ?: ""
        pendingRequests.remove(reqId)
        result
    }

    suspend fun callSignedPostApi(relativeUrl: String, formBody: String): String = withContext(Dispatchers.Main) {
        val reqId = reqCounter.getAndIncrement()
        val deferred = CompletableDeferred<String>()
        pendingRequests[reqId] = deferred
        val js = "window.__dtCallPost && window.__dtCallPost($reqId, ${JSONObject.quote(relativeUrl)}, ${JSONObject.quote(formBody)});"
        mainWebView.evaluateJavascript(js, null)
        val result = withTimeoutOrNull(14_000) { deferred.await() } ?: ""
        pendingRequests.remove(reqId)
        result
    }

    suspend fun callLiveSignedApi(relativeOrFullUrl: String): String = withContext(Dispatchers.Main) {
        val wv = liveWebView ?: obtainLiveWebView()
        val reqId = reqCounter.getAndIncrement()
        val deferred = CompletableDeferred<String>()
        pendingRequests[reqId] = deferred
        val js = "window.__dtLiveCall && window.__dtLiveCall($reqId, ${JSONObject.quote(relativeOrFullUrl)});"
        wv.evaluateJavascript(js, null)
        val result = withTimeoutOrNull(14_000) { deferred.await() } ?: ""
        pendingRequests.remove(reqId)
        result
    }

    private fun updateStatus(msg: String) {
        lastCapturedStatus = msg
        mainHandler.post { onEngineStatusChanged(msg) }
    }

    inner class MainJsBridge {
        @JavascriptInterface
        fun onBridgeResponse(reqId: Int, status: Int, body: String) {
            Log.d(TAG, "BridgeResp req=$reqId status=$status len=${body.length}")
            pendingRequests[reqId]?.complete(body)
        }

        @JavascriptInterface
        fun onPassiveResponse(url: String, body: String) {
            if (url.contains("/aweme/v1/web/tab/feed") || url.contains("/aweme/v1/web/module/feed")) {
                val videos = DouyinJsonParser.parseFeedVideos(body)
                Log.i(TAG, "Passive feed captured: ${videos.size} videos from ${url.take(60)}")
                if (videos.isNotEmpty()) {
                    isEngineReady = true
                    updateStatus("已捕获推荐流 (${videos.size}条)")
                    mainHandler.post { onPassiveFeedCaptured(videos) }
                }
            } else if (url.contains("get_qrcode") || url.contains("check_qrconnect")) {
                if (url.contains("check_qrconnect")) {
                    lastPassivePollBody = body
                }
                try {
                    val root = JsonParser.parseString(body).asJsonObject
                    val data = root.getAsJsonObject("data")
                    val token = data?.get("token")?.asString.orEmpty()
                    val qrUrl = data?.get("qrcode_index_url")?.asString.orEmpty()
                    val qrBase64 = data?.get("qrcode")?.asString.orEmpty()
                    val now = System.currentTimeMillis()
                    val expSec = data?.get("expire_time")?.asLong ?: 0L
                    val expMs = if (expSec > 1_000_000_000L) expSec * 1000L else (now + 58_000L)
                    if (token.isNotBlank() && (qrUrl.isNotBlank() || qrBase64.isNotBlank())) {
                        val session = QrCodeSession(
                            ok = true,
                            token = token,
                            qrUrl = qrUrl,
                            qrBase64 = qrBase64,
                            expireTimeMs = expMs
                        )
                        val isNewToken = cachedPassiveQr?.token != token
                        cachedPassiveQr = session
                        cachedPassiveQrTimeMs = now
                        val src = if (url.contains("get_qrcode")) "get_qrcode" else "check_qrconnect"
                        val remSec = ((expMs - now) / 1000L).coerceAtLeast(1L)
                        Log.i(TAG, "Passive QR captured! src=$src token=${token.take(10)} rem=${remSec}s new=$isNewToken")
                        ssoQrDeferred?.complete(session)
                        ssoQrDeferred = null
                        if (isNewToken) {
                            mainHandler.post { onQrSessionUpdated?.invoke(session) }
                        }
                    } else if (url.contains("check_qrconnect")) {
                        val st = data?.get("status")?.asString.orEmpty()
                        if (st == "2" || st == "scanned") {
                            mainHandler.post { onQrPollStatusUpdated?.invoke(QrPollStatus("2", message = "已扫码，请在手机上点击确认登录")) }
                        } else if (st == "3" || st == "confirmed") {
                            CookieManager.getInstance().flush()
                            mainHandler.post { onQrPollStatusUpdated?.invoke(QrPollStatus("3", message = "登录成功！正在同步账号...")) }
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    inner class SsoJsBridge {
        @JavascriptInterface
        fun onSsoResponse(reqId: Int, status: Int, body: String) {
            Log.d(TAG, "SsoResp req=$reqId status=$status len=${body.length}")
            pendingRequests[reqId]?.complete(body)
        }

        @JavascriptInterface
        fun onSearchResponse(url: String, body: String) {
            val videos = DouyinJsonParser.parseFeedVideos(body)
            Log.i(TAG, "Passive search captured: ${videos.size} videos len=${body.length} from ${url.take(70)}")
            if (videos.isNotEmpty()) {
                searchDeferred?.complete(videos)
                searchDeferred = null
            }
        }
    }

    inner class LiveJsBridge {
        @JavascriptInterface
        fun onLiveBridgeResponse(reqId: Int, status: Int, body: String) {
            Log.d(TAG, "LiveBridgeResp req=$reqId status=$status len=${body.length}")
            pendingRequests[reqId]?.complete(body)
        }

        @JavascriptInterface
        fun onLivePassiveResponse(url: String, body: String) {
            if (url.contains("/webcast/web/partition/") || url.contains("/webcast/web/feed/")) {
                val rooms = DouyinJsonParser.parseLiveRooms(body)
                if (rooms.isNotEmpty()) {
                    Log.i(TAG, "Passive live rooms captured: ${rooms.size} from ${url.take(70)}")
                    isLiveEngineReady = true
                    liveReadyDeferred?.complete(true)
                    liveReadyDeferred = null
                    mainHandler.post { onPassiveLiveCaptured(rooms) }
                }
            }
        }

        @JavascriptInterface
        fun onLiveDanmaku(text: String) {
            val cleaned = text.trim()
            if (cleaned.isNotBlank()) {
                Log.d(TAG, "LiveDanmaku: $cleaned")
                mainHandler.post { onLiveDanmakuReceived(cleaned) }
            }
        }
    }

    private val POLYFILL_AND_HOOK_JS = """
        (function() {
            if (!Object.hasOwn) {
                Object.hasOwn = function(obj, prop) { return Object.prototype.hasOwnProperty.call(obj, prop); };
            }
            if (!Array.prototype.at) {
                Array.prototype.at = function(n) { n = Math.trunc(n) || 0; if (n < 0) n += this.length; return (n < 0 || n >= this.length) ? undefined : this[n]; };
            }
            if (!String.prototype.at) {
                String.prototype.at = function(n) { n = Math.trunc(n) || 0; if (n < 0) n += this.length; return (n < 0 || n >= this.length) ? undefined : this.charAt(n); };
            }
            if (!String.prototype.replaceAll) {
                String.prototype.replaceAll = function(str, newStr) {
                    if (Object.prototype.toString.call(str).toLowerCase() === '[object regexp]') return this.replace(str, newStr);
                    return this.split(str).join(newStr);
                };
            }
            if (!window.__dtHooked) {
                window.__dtHooked = true;
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__dtUrl = typeof url === 'string' ? url : '';
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    var self = this;
                    this.addEventListener('load', function() {
                        try {
                            var u = self.__dtUrl || '';
                            if ((u.indexOf('/aweme/v1/web/') !== -1 || u.indexOf('get_qrcode') !== -1 || u.indexOf('check_qrconnect') !== -1) && self.responseText) {
                                DouyinNative.onPassiveResponse(u, self.responseText);
                            }
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };
                var origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = function(input, init) {
                        var url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                        return origFetch.apply(this, arguments).then(function(resp) {
                            if (url.indexOf('/aweme/v1/web/') !== -1 || url.indexOf('get_qrcode') !== -1 || url.indexOf('check_qrconnect') !== -1) {
                                resp.clone().text().then(function(txt) {
                                    try { DouyinNative.onPassiveResponse(url, txt); } catch (e) {}
                                }).catch(function(){});
                            }
                            return resp;
                        });
                    };
                }
            }
            window.__dtCall = function(reqId, url) {
                try {
                    var xhr = new XMLHttpRequest();
                    xhr.open('GET', url, true);
                    xhr.withCredentials = true;
                    xhr.onreadystatechange = function() {
                        if (xhr.readyState === 4) {
                            DouyinNative.onBridgeResponse(reqId, xhr.status, xhr.responseText || '');
                        }
                    };
                    xhr.onerror = function() { DouyinNative.onBridgeResponse(reqId, 0, ''); };
                    xhr.send();
                } catch (e) {
                    DouyinNative.onBridgeResponse(reqId, -1, '');
                }
            };
            window.__dtCallPost = function(reqId, url, formBody) {
                try {
                    var xhr = new XMLHttpRequest();
                    xhr.open('POST', url, true);
                    xhr.withCredentials = true;
                    xhr.setRequestHeader('Content-Type', 'application/x-www-form-urlencoded');
                    xhr.onreadystatechange = function() {
                        if (xhr.readyState === 4) {
                            DouyinNative.onBridgeResponse(reqId, xhr.status, xhr.responseText || '');
                        }
                    };
                    xhr.onerror = function() { DouyinNative.onBridgeResponse(reqId, 0, ''); };
                    xhr.send(formBody || '');
                } catch (e) {
                    DouyinNative.onBridgeResponse(reqId, -1, '');
                }
            };
        })();
    """.trimIndent()


    private val SEARCH_HOOK_JS = """
            (function() {
                if (!Object.hasOwn) {
                    Object.hasOwn = function(obj, prop) { return Object.prototype.hasOwnProperty.call(obj, prop); };
                }
                if (!Array.prototype.at) {
                    Array.prototype.at = function(n) { n = Math.trunc(n) || 0; if (n < 0) n += this.length; return (n < 0 || n >= this.length) ? undefined : this[n]; };
                }
                if (!String.prototype.replaceAll) {
                    String.prototype.replaceAll = function(str, newStr) {
                        if (Object.prototype.toString.call(str).toLowerCase() === '[object regexp]') return this.replace(str, newStr);
                        return this.split(str).join(newStr);
                    };
                }
                if (!window.__dtSearchHooked) {
                    window.__dtSearchHooked = true;
                    var origOpen = XMLHttpRequest.prototype.open;
                    var origSend = XMLHttpRequest.prototype.send;
                    XMLHttpRequest.prototype.open = function(method, url) {
                        this.__dtSUrl = typeof url === 'string' ? url : '';
                        return origOpen.apply(this, arguments);
                    };
                    XMLHttpRequest.prototype.send = function() {
                        var self = this;
                        this.addEventListener('load', function() {
                            try {
                                var u = self.__dtSUrl || '';
                                if ((u.indexOf('/search/item') !== -1 || u.indexOf('/general/search/single') !== -1 || u.indexOf('/search/single') !== -1) && self.responseText) {
                                    SsoNative.onSearchResponse(u, self.responseText);
                                }
                            } catch (e) {}
                        });
                        return origSend.apply(this, arguments);
                    };
                    var origFetch = window.fetch;
                    if (origFetch) {
                        window.fetch = function(input, init) {
                            var url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                            return origFetch.apply(this, arguments).then(function(resp) {
                                if (url.indexOf('/search/item') !== -1 || url.indexOf('/general/search/single') !== -1 || url.indexOf('/search/single') !== -1) {
                                    resp.clone().text().then(function(txt) {
                                        try { SsoNative.onSearchResponse(url, txt); } catch (e) {}
                                    }).catch(function(){});
                                }
                                return resp;
                            });
                        };
                    }
                }
                try {
                    var rd = document.getElementById('RENDER_DATA');
                    if (rd && rd.textContent && rd.textContent.length > 200) {
                        SsoNative.onSearchResponse('ssr_render_data', decodeURIComponent(rd.textContent));
                    }
                } catch (e) {}
            })();
        """.trimIndent()

    private val LIVE_POLYFILL_AND_HOOK_JS = """
        (function() {
            if (!Object.hasOwn) {
                Object.hasOwn = function(obj, prop) { return Object.prototype.hasOwnProperty.call(obj, prop); };
            }
            if (!Array.prototype.at) {
                Array.prototype.at = function(n) { n = Math.trunc(n) || 0; if (n < 0) n += this.length; return (n < 0 || n >= this.length) ? undefined : this[n]; };
            }
            if (!String.prototype.at) {
                String.prototype.at = function(n) { n = Math.trunc(n) || 0; if (n < 0) n += this.length; return (n < 0 || n >= this.length) ? undefined : this.charAt(n); };
            }
            if (!String.prototype.replaceAll) {
                String.prototype.replaceAll = function(str, newStr) {
                    if (Object.prototype.toString.call(str).toLowerCase() === '[object regexp]') return this.replace(str, newStr);
                    return this.split(str).join(newStr);
                };
            }
            if (!window.__dtLiveHooked) {
                window.__dtLiveHooked = true;
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(method, url) {
                    this.__dtUrl = typeof url === 'string' ? url : '';
                    return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function() {
                    var self = this;
                    this.addEventListener('load', function() {
                        try {
                            var u = self.__dtUrl || '';
                            if (u.indexOf('/webcast/web/') !== -1 && self.responseText) {
                                LiveNative.onLivePassiveResponse(u, self.responseText);
                            }
                        } catch (e) {}
                    });
                    return origSend.apply(this, arguments);
                };
                var origFetch = window.fetch;
                if (origFetch) {
                    window.fetch = function(input, init) {
                        var url = typeof input === 'string' ? input : (input && input.url ? input.url : '');
                        return origFetch.apply(this, arguments).then(function(resp) {
                            if (url.indexOf('/webcast/web/') !== -1) {
                                resp.clone().text().then(function(txt) {
                                    try { LiveNative.onLivePassiveResponse(url, txt); } catch (e) {}
                                }).catch(function(){});
                            }
                            return resp;
                        });
                    };
                }
            }
            window.__dtLiveCall = function(reqId, url) {
                try {
                    var xhr = new XMLHttpRequest();
                    xhr.open('GET', url, true);
                    xhr.withCredentials = true;
                    xhr.onreadystatechange = function() {
                        if (xhr.readyState === 4) {
                            LiveNative.onLiveBridgeResponse(reqId, xhr.status, xhr.responseText || '');
                        }
                    };
                    xhr.onerror = function() { LiveNative.onLiveBridgeResponse(reqId, 0, ''); };
                    xhr.send();
                } catch (e) {
                    LiveNative.onLiveBridgeResponse(reqId, -1, '');
                }
            };
        })();
    """.trimIndent()

    private val LIVE_DANMAKU_OBSERVER_JS = """
        (function() {
            if (window.__dtLiveDmRunning) return;
            window.__dtLiveDmRunning = true;
            var seen = new WeakSet();
            var recent = [];
            function emitText(raw) {
                var t = (raw || '').replace(/\s+/g, ' ').trim();
                if (!t || t.length < 2 || t.length > 80) return;
                // Skip pure system join/welcome noise
                if (t.indexOf('来了') !== -1 && t.indexOf('：') === -1 && t.indexOf(':') === -1) return;
                if (t.indexOf('欢迎来到直播间') !== -1 || t.indexOf('抖音严禁') !== -1) return;
                if (recent.indexOf(t) !== -1) return;
                recent.push(t);
                if (recent.length > 30) recent.shift();
                try { LiveNative.onLiveDanmaku(t); } catch(e) {}
            }
            function scanNodes(root) {
                if (!root || !root.querySelectorAll) return;
                var items = root.querySelectorAll('.webcast-chatroom___item, [class*="webcast-chatroom___item"], [data-e2e="chat-message"]');
                for (var i = 0; i < items.length; i++) {
                    var el = items[i];
                    if (seen.has(el)) continue;
                    seen.add(el);
                    var content = el.querySelector('.webcast-chatroom___content-with-emoji-text, [class*="content-with-emoji"]');
                    var txt = content ? content.innerText : el.innerText;
                    emitText(txt);
                }
            }
            console.log('[DT-LIVE] Danmaku MutationObserver installed');
            scanNodes(document);
            var obs = new MutationObserver(function(muts) {
                for (var i = 0; i < muts.length; i++) {
                    var added = muts[i].addedNodes;
                    for (var j = 0; j < added.length; j++) {
                        var node = added[j];
                        if (node.nodeType === 1) {
                            var cls = (node.className && typeof node.className === 'string') ? node.className : '';
                            if (cls.indexOf('webcast-chatroom___item') !== -1) {
                                if (!seen.has(node)) {
                                    seen.add(node);
                                    var c = node.querySelector('.webcast-chatroom___content-with-emoji-text, [class*="content-with-emoji"]');
                                    emitText(c ? c.innerText : node.innerText);
                                }
                            } else {
                                scanNodes(node);
                            }
                        }
                    }
                }
            });
            obs.observe(document.body || document.documentElement, { childList: true, subtree: true });
        })();
    """.trimIndent()
}
