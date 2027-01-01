package com.doutelly.tv.lan

import android.util.Log
import com.google.gson.JsonParser
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

object LanCompanionProtocol {
    val ALLOWED_REMOTE_ACTIONS = setOf(
        "prev", "next", "play_pause", "seek_back", "seek_fwd",
        "vol_up", "vol_down", "mute", "speed", "quality", "live_line",
        "danmaku", "comments", "menu", "back", "filter", "auto_next",
        "recommend", "live_hot", "live_follow"
    )

    fun extractJsonField(body: String, key: String): String {
        if (body.isBlank()) return ""
        return try {
            val el = JsonParser.parseString(body).asJsonObject.get(key) ?: return ""
            if (el.isJsonNull) "" else el.asString.orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
    }

    fun isValidRemoteAction(action: String): Boolean {
        if (action.isBlank()) return false
        return action in ALLOWED_REMOTE_ACTIONS || action.startsWith("channel_")
    }
}

class LanCompanionServer(
    private val port: Int = 8990,
    private val onSmsSendRequested: (String, (Boolean, String) -> Unit) -> Unit,
    private val onSmsVerifyRequested: (String, (Boolean, String) -> Unit) -> Unit,
    private val onCastLinkReceived: (String, (Boolean, String) -> Unit) -> Unit,
    private val onCookieReceived: (String, String, (Boolean, String) -> Unit) -> Unit = { _, _, cb -> cb(false, "未启用") },
    private val onProfileSwitchRequested: (String, (Boolean, String) -> Unit) -> Unit = { _, cb -> cb(false, "未启用") },
    private val onSearchReceived: (String) -> Unit,
    private val onRemoteAction: (String) -> Unit,
    private val getLoginStatusJson: () -> String
) {
    companion object {
        private const val TAG = "LanCompanion"

        fun getLocalIpAddress(): String {
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress.orEmpty()
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                                return ip
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            return "127.0.0.1"
        }
    }

    private var serverSocket: ServerSocket? = null
    @Volatile
    private var running = false
    private val executor = Executors.newCachedThreadPool()

    fun getUrl(): String = "http://${getLocalIpAddress()}:$port/"

    fun start() {
        if (running) return
        running = true
        executor.execute {
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                Log.i(TAG, "LAN companion server started on ${getUrl()}")
                while (running) {
                    val client = ss.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (e: Exception) {
                if (running) Log.w(TAG, "Server error: ${e.message}")
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            try {
                s.soTimeout = 15000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val path = parts[1].substringBefore("?")

                var contentLength = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.lowercase().startsWith("content-length:")) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }

                val body = if (contentLength > 0 && contentLength < 128 * 1024) {
                    val buf = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(buf, read, contentLength - read)
                        if (n <= 0) break
                        read += n
                    }
                    String(buf, 0, read)
                } else ""

                val out = s.getOutputStream()
                when {
                    method == "OPTIONS" -> {
                        writeResponse(out, 200, "text/plain; charset=utf-8", "")
                    }
                    method == "GET" && path == "/" -> {
                        writeResponse(out, 200, "text/html; charset=utf-8", HTML_PAGE)
                    }
                    method == "GET" && path == "/api/status" -> {
                        writeResponse(out, 200, "application/json; charset=utf-8", getLoginStatusJson())
                    }
                    method == "POST" && path == "/api/cast" -> {
                        val text = LanCompanionProtocol.extractJsonField(body, "text")
                        awaitCallback(out, 12000L, "解析超时") { cb -> onCastLinkReceived(text, cb) }
                    }
                    method == "POST" && path == "/api/cookie" -> {
                        val cookie = LanCompanionProtocol.extractJsonField(body, "cookie")
                        val label = LanCompanionProtocol.extractJsonField(body, "label")
                        if (cookie.isBlank()) {
                            writeResponse(out, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"Cookie 不能为空"}""")
                        } else {
                            awaitCallback(out, 4000L, "推送超时") { cb -> onCookieReceived(cookie, label, cb) }
                        }
                    }
                    method == "POST" && path == "/api/profile/switch" -> {
                        val profileId = LanCompanionProtocol.extractJsonField(body, "id")
                        awaitCallback(out, 4000L, "切换超时") { cb -> onProfileSwitchRequested(profileId, cb) }
                    }
                    method == "POST" && path == "/api/sms/send" -> {
                        val phone = LanCompanionProtocol.extractJsonField(body, "phone")
                        awaitCallback(out, 4000L, "发送失败") { cb -> onSmsSendRequested(phone, cb) }
                    }
                    method == "POST" && path == "/api/sms/verify" -> {
                        val code = LanCompanionProtocol.extractJsonField(body, "code")
                        awaitCallback(out, 4000L, "提交失败") { cb -> onSmsVerifyRequested(code, cb) }
                    }
                    method == "POST" && path == "/api/search" -> {
                        val kw = LanCompanionProtocol.extractJsonField(body, "keyword")
                        if (kw.isNotBlank()) {
                            onSearchReceived(kw)
                            val resp = JSONObject().put("ok", true).put("msg", "已推送搜索：$kw").toString()
                            writeResponse(out, 200, "application/json; charset=utf-8", resp)
                        } else {
                            writeResponse(out, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"关键词不能为空"}""")
                        }
                    }
                    method == "POST" && path == "/api/remote" -> {
                        val action = LanCompanionProtocol.extractJsonField(body, "action")
                        if (LanCompanionProtocol.isValidRemoteAction(action)) {
                            onRemoteAction(action)
                            writeResponse(out, 200, "application/json; charset=utf-8", """{"ok":true,"msg":"指令已发送"}""")
                        } else {
                            writeResponse(out, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"无效指令"}""")
                        }
                    }
                    else -> {
                        writeResponse(out, 404, "text/plain; charset=utf-8", "Not Found")
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Client handle err: ${e.message}")
            }
        }
    }

    private fun awaitCallback(
        out: OutputStream,
        timeoutMs: Long,
        timeoutMsg: String,
        invoke: ((Boolean, String) -> Unit) -> Unit
    ) {
        var resOk = false
        var resMsg = timeoutMsg
        val lock = Object()
        var done = false
        invoke { ok, msg ->
            synchronized(lock) {
                resOk = ok
                resMsg = msg
                done = true
                lock.notifyAll()
            }
        }
        synchronized(lock) {
            if (!done) lock.wait(timeoutMs)
        }
        val resp = JSONObject().put("ok", resOk).put("msg", resMsg).toString()
        writeResponse(out, if (resOk) 200 else 400, "application/json; charset=utf-8", resp)
    }

    private fun writeResponse(out: OutputStream, status: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = if (status == 200) "OK" else "Error"
        val header = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Access-Control-Allow-Headers: Content-Type\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    private val HTML_PAGE = """
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>抖视 DouTelly · 手机伴侣 2.0</title>
<style>
  :root{--bg:#06080f;--card:rgba(18,23,36,.88);--border:rgba(255,255,255,.10);--cyan:#00f2ea;--pink:#fe2c55;--text:#f8fafc;--muted:#94a3b8;}
  *{box-sizing:border-box;-webkit-tap-highlight-color:transparent;}
  body{margin:0;padding:16px 14px 28px;background:radial-gradient(circle at top right,rgba(0,242,234,.12),transparent 42%),radial-gradient(circle at bottom left,rgba(254,44,85,.12),transparent 45%),var(--bg);color:var(--text);font-family:-apple-system,BlinkMacSystemFont,"SF Pro Display",sans-serif;}
  .brand{display:flex;align-items:center;justify-content:space-between;margin-bottom:12px;}
  .brand h1{margin:0;font-size:20px;letter-spacing:.3px;background:linear-gradient(90deg,var(--cyan),#fff 55%,var(--pink));-webkit-background-clip:text;-webkit-text-fill-color:transparent;}
  .badge{font-size:12px;padding:4px 10px;border-radius:999px;background:rgba(255,255,255,.06);color:var(--muted);border:1px solid var(--border);}
  .now{background:linear-gradient(135deg,rgba(0,242,234,.10),rgba(254,44,85,.08));border:1px solid rgba(255,255,255,.14);border-radius:16px;padding:12px 14px;margin-bottom:12px;}
  .now-title{font-size:14px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
  .now-sub{font-size:12px;color:var(--muted);margin-top:4px;display:flex;justify-content:space-between;gap:8px;}
  .card{background:var(--card);border:1px solid var(--border);border-radius:18px;padding:14px;margin-bottom:12px;backdrop-filter:blur(12px);}
  h2{margin:0 0 8px;font-size:15px;color:var(--cyan);display:flex;align-items:center;justify-content:space-between;}
  p{margin:0 0 10px;font-size:12px;color:var(--muted);line-height:1.45;}
  input,textarea{width:100%;background:rgba(6,8,15,.85);color:#fff;border:1px solid rgba(255,255,255,.14);border-radius:12px;padding:10px 12px;font-size:14px;margin-bottom:8px;outline:none;}
  input:focus,textarea:focus{border-color:var(--cyan);}
  .row{display:flex;gap:8px;align-items:center;}
  .row input{flex:1;margin-bottom:0;}
  button{width:100%;padding:11px 12px;border:0;border-radius:12px;background:var(--pink);color:#fff;font-size:14px;font-weight:600;cursor:pointer;transition:transform .08s ease,opacity .12s;}
  button:active{transform:scale(.97);opacity:.85;}
  .btn-cyan{background:var(--cyan);color:#041016;}
  .btn-sm{width:auto;padding:10px 14px;white-space:nowrap;font-size:13px;}
  .grid3{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;}
  .grid4{display:grid;grid-template-columns:repeat(4,1fr);gap:7px;margin-top:8px;}
  .btn-remote{background:rgba(255,255,255,.07);border:1px solid rgba(255,255,255,.11);color:#e2e8f0;font-size:13px;padding:11px 4px;border-radius:12px;}
  .btn-primary{background:linear-gradient(135deg,#00d9d2,#00a6d6);color:#041218;border:0;}
  .pills{display:flex;flex-wrap:wrap;gap:7px;}
  .pill{width:auto;padding:6px 12px;border-radius:999px;font-size:12px;background:rgba(255,255,255,.08);border:1px solid var(--border);color:#e2e8f0;}
  .pill.active{background:rgba(0,242,234,.2);border-color:var(--cyan);color:var(--cyan);}
  .msg{margin-top:6px;font-size:12px;color:#34d399;min-height:16px;}
  details summary{cursor:pointer;font-size:13px;color:var(--muted);list-style:none;}
  footer{text-align:center;margin-top:14px;font-size:12px;color:#64748b;}
  footer a{color:var(--cyan);text-decoration:none;}
</style>
</head>
<body>
  <div class="brand">
    <h1>抖视 DouTelly</h1>
    <span id="loginBadge" class="badge">连接中...</span>
  </div>

  <div class="now">
    <div id="nowTitle" class="now-title">正在同步大屏播放状态...</div>
    <div class="now-sub">
      <span id="nowAuthor">@抖视 TV</span>
      <span id="nowMeta">--</span>
    </div>
  </div>

  <div class="card">
    <h2>🎮 全能虚拟遥控器</h2>
    <div class="grid3">
      <button class="btn-remote" onclick="act('prev')">⬆️ 上一条</button>
      <button class="btn-remote btn-primary" onclick="act('play_pause')">⏯ 播放/暂停</button>
      <button class="btn-remote" onclick="act('next')">⬇️ 下一条</button>
      <button class="btn-remote" onclick="act('seek_back')">⏪ -10s</button>
      <button class="btn-remote" onclick="act('speed')">⚡ 切换倍速</button>
      <button class="btn-remote" onclick="act('seek_fwd')">⏩ +10s</button>
      <button class="btn-remote" onclick="act('vol_down')">🔉 音量-</button>
      <button class="btn-remote" onclick="act('mute')">🔇 静音</button>
      <button class="btn-remote" onclick="act('vol_up')">🔊 音量+</button>
    </div>
    <div class="grid4">
      <button class="btn-remote" onclick="act('comments')">💬 评论</button>
      <button class="btn-remote" onclick="act('danmaku')">🗯 弹幕</button>
      <button class="btn-remote" onclick="act('quality')">📺 画质</button>
      <button class="btn-remote" onclick="act('live_line')">📡 切线</button>
      <button class="btn-remote" onclick="act('menu')">☰ 菜单</button>
      <button class="btn-remote" onclick="act('back')">⬅ 返回</button>
      <button class="btn-remote" onclick="act('filter')">🎞 过滤</button>
      <button class="btn-remote" onclick="act('auto_next')">🔁 连播</button>
    </div>
  </div>

  <div class="card">
    <h2>🚀 投屏 & 远程搜片</h2>
    <div class="row" style="margin-bottom:8px;">
      <input id="searchKw" placeholder="输入关键词推送到电视搜索..." />
      <button class="btn-cyan btn-sm" onclick="pushSearch()">🔍 搜索</button>
    </div>
    <textarea id="castText" rows="2" placeholder="粘贴抖音分享口令 / v.douyin.com 短链 / 视频 ID，零风控秒投屏..."></textarea>
    <button onclick="castVideo()">🚀 一键投屏到电视</button>
    <div id="castMsg" class="msg"></div>
  </div>

  <div class="card">
    <h2>📺 频道 & 分区直达</h2>
    <div class="grid3">
      <button class="btn-remote" onclick="act('recommend')">🔥 推荐流</button>
      <button class="btn-remote" onclick="act('live_hot')">🔴 热门直播</button>
      <button class="btn-remote" onclick="act('live_follow')">📡 关注直播</button>
      <button class="btn-remote" onclick="act('channel_300203')">📚 知识区</button>
      <button class="btn-remote" onclick="act('channel_300205')">🎮 游戏区</button>
      <button class="btn-remote" onclick="act('channel_300204')">🍜 美食区</button>
      <button class="btn-remote" onclick="act('channel_300206')">🎌 二次元</button>
      <button class="btn-remote" onclick="act('channel_300209')">🎵 音乐区</button>
      <button class="btn-remote" onclick="act('channel_300207')">⚽ 体育区</button>
    </div>
  </div>

  <div class="card" id="profileCard" style="display:none;">
    <h2>👥 客厅成员切换（谁在观看？）</h2>
    <div id="profilePills" class="pills"></div>
    <div id="profileMsg" class="msg"></div>
  </div>

  <div class="card">
    <h2>📱 手机短信一键登录电视</h2>
    <div class="row" style="margin-bottom:8px;">
      <input id="phone" type="tel" maxlength="11" placeholder="输入 11 位抖音手机号" />
      <button class="btn-cyan btn-sm" onclick="sendSms()">获取验证码</button>
    </div>
    <div class="row">
      <input id="code" type="number" maxlength="6" placeholder="输入短信验证码" />
      <button class="btn-sm" onclick="verifySms()">一键登录</button>
    </div>
    <div id="smsMsg" class="msg"></div>
    <details style="margin-top:8px;">
      <summary>⚙️ 高级：直接推送浏览器 Cookie ▾</summary>
      <div style="margin-top:8px;">
        <input id="cookieLabel" placeholder="成员备注名（可选，例如：爸爸 / 妈妈）" />
        <textarea id="cookieText" rows="2" placeholder="粘贴 douyin.com 完整 Cookie..."></textarea>
        <button class="btn-cyan" onclick="pushCookie()">🍪 推送 Cookie 并保存成员</button>
        <div id="cookieMsg" class="msg"></div>
      </div>
    </details>
  </div>

  <footer>
    完全免费开源 · 谨防倒卖 · <a href="https://github.com/qaqmin/doutelly" target="_blank">github.com/qaqmin/doutelly</a>
  </footer>

<script>
async function refreshStatus(){
  try{
    const r=await fetch('/api/status');
    const d=await r.json();
    const el=document.getElementById('loginBadge');
    if(d.loggedIn){
      el.innerText='● '+(d.nickname||'已登录');
      el.style.color='#34d399';
    }else{
      el.innerText='游客模式';
      el.style.color='#94a3b8';
    }
    if(d.title) document.getElementById('nowTitle').innerText=d.title;
    if(d.author) document.getElementById('nowAuthor').innerText=d.author;
    const meta=[];
    if(d.tab) meta.push(d.tab);
    if(d.speed) meta.push(d.speed+'x');
    if(d.quality) meta.push(d.quality);
    document.getElementById('nowMeta').innerText=meta.join(' · ')||'就绪';

    if(Array.isArray(d.profiles) && d.profiles.length>0){
      document.getElementById('profileCard').style.display='block';
      const box=document.getElementById('profilePills');
      box.innerHTML='';
      d.profiles.forEach(p=>{
        const b=document.createElement('button');
        b.className='pill'+(p.active?' active':'');
        b.innerText=p.label;
        b.onclick=()=>switchProfile(p.id);
        box.appendChild(b);
      });
    }
  }catch(e){}
}
async function pushSearch(){
  const keyword=document.getElementById('searchKw').value.trim();
  if(!keyword) return;
  const r=await fetch('/api/search',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({keyword})});
  const d=await r.json();
  document.getElementById('castMsg').innerText=d.msg;
}
async function castVideo(){
  const text=document.getElementById('castText').value.trim();
  if(!text){document.getElementById('castMsg').innerText='请先粘贴抖音分享链接';return;}
  document.getElementById('castMsg').innerText='正在解析并推送到电视...';
  const r=await fetch('/api/cast',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({text})});
  const d=await r.json();
  document.getElementById('castMsg').innerText=d.msg;
}
async function pushCookie(){
  const cookie=document.getElementById('cookieText').value.trim();
  const label=document.getElementById('cookieLabel').value.trim();
  if(!cookie){document.getElementById('cookieMsg').innerText='请先粘贴 Cookie';return;}
  const r=await fetch('/api/cookie',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({cookie,label})});
  const d=await r.json();
  document.getElementById('cookieMsg').innerText=d.msg;
  setTimeout(refreshStatus, 1800);
}
async function switchProfile(id){
  const r=await fetch('/api/profile/switch',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id})});
  const d=await r.json();
  document.getElementById('profileMsg').innerText=d.msg;
  setTimeout(refreshStatus, 1500);
}
async function sendSms(){
  const phone=document.getElementById('phone').value.trim();
  const r=await fetch('/api/sms/send',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({phone})});
  const d=await r.json();
  document.getElementById('smsMsg').innerText=d.msg;
}
async function verifySms(){
  const code=document.getElementById('code').value.trim();
  const r=await fetch('/api/sms/verify',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({code})});
  const d=await r.json();
  document.getElementById('smsMsg').innerText=d.msg;
  setTimeout(refreshStatus, 3000);
}
async function act(action){
  await fetch('/api/remote',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({action})});
  setTimeout(refreshStatus, 600);
}
refreshStatus();
setInterval(refreshStatus, 4000);
</script>
</body>
</html>
""".trimIndent()
}
