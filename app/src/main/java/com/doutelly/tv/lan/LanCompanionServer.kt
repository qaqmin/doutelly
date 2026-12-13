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

class LanCompanionServer(
    private val port: Int = 8990,
    private val onSmsSendRequested: (String, (Boolean, String) -> Unit) -> Unit,
    private val onSmsVerifyRequested: (String, (Boolean, String) -> Unit) -> Unit,
    private val onCastLinkReceived: (String, (Boolean, String) -> Unit) -> Unit,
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

                val body = if (contentLength > 0 && contentLength < 64 * 1024) {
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
                    method == "GET" && path == "/" -> {
                        writeResponse(out, 200, "text/html; charset=utf-8", HTML_PAGE)
                    }
                    method == "GET" && path == "/api/status" -> {
                        writeResponse(out, 200, "application/json; charset=utf-8", getLoginStatusJson())
                    }
                    method == "POST" && path == "/api/cast" -> {
                        val text = extractJsonField(body, "text")
                        var resOk = false
                        var resMsg = "解析超时"
                        val lock = Object()
                        var done = false
                        onCastLinkReceived(text) { ok, msg ->
                            synchronized(lock) {
                                resOk = ok
                                resMsg = msg
                                done = true
                                lock.notifyAll()
                            }
                        }
                        synchronized(lock) {
                            if (!done) lock.wait(12000)
                        }
                        val resp = JSONObject().put("ok", resOk).put("msg", resMsg).toString()
                        writeResponse(out, if (resOk) 200 else 400, "application/json; charset=utf-8", resp)
                    }
                    method == "POST" && path == "/api/sms/send" -> {
                        val phone = extractJsonField(body, "phone")
                        var resOk = false
                        var resMsg = "发送失败"
                        val lock = Object()
                        var done = false
                        onSmsSendRequested(phone) { ok, msg ->
                            synchronized(lock) {
                                resOk = ok
                                resMsg = msg
                                done = true
                                lock.notifyAll()
                            }
                        }
                        synchronized(lock) {
                            if (!done) lock.wait(4000)
                        }
                        val resp = JSONObject().put("ok", resOk).put("msg", resMsg).toString()
                        writeResponse(out, if (resOk) 200 else 400, "application/json; charset=utf-8", resp)
                    }
                    method == "POST" && path == "/api/sms/verify" -> {
                        val code = extractJsonField(body, "code")
                        var resOk = false
                        var resMsg = "提交失败"
                        val lock = Object()
                        var done = false
                        onSmsVerifyRequested(code) { ok, msg ->
                            synchronized(lock) {
                                resOk = ok
                                resMsg = msg
                                done = true
                                lock.notifyAll()
                            }
                        }
                        synchronized(lock) {
                            if (!done) lock.wait(4000)
                        }
                        val resp = JSONObject().put("ok", resOk).put("msg", resMsg).toString()
                        writeResponse(out, if (resOk) 200 else 400, "application/json; charset=utf-8", resp)
                    }
                    method == "POST" && path == "/api/search" -> {
                        val kw = extractJsonField(body, "keyword")
                        if (kw.isNotBlank()) {
                            onSearchReceived(kw)
                            val resp = JSONObject().put("ok", true).put("msg", "已推送搜索：$kw").toString()
                            writeResponse(out, 200, "application/json; charset=utf-8", resp)
                        } else {
                            writeResponse(out, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"关键词不能为空"}""")
                        }
                    }
                    method == "POST" && path == "/api/remote" -> {
                        val action = extractJsonField(body, "action")
                        if (action.isNotBlank()) {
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

    private fun extractJsonField(body: String, key: String): String {
        return try {
            JsonParser.parseString(body).asJsonObject.get(key)?.asString.orEmpty().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun writeResponse(out: OutputStream, status: Int, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = if (status == 200) "OK" else "Error"
        val header = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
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
<title>抖视 DouTelly · 手机投屏与遥控</title>
<style>
  body{margin:0;padding:16px;background:#0a0c12;color:#f3f4f6;font-family:-apple-system,BlinkMacSystemFont,sans-serif;}
  .brand{display:flex;align-items:center;justify-content:space-between;margin-bottom:14px;}
  .brand h1{margin:0;font-size:20px;background:linear-gradient(90deg,#00f2ea,#fe2c55);-webkit-background-clip:text;-webkit-text-fill-color:transparent;}
  .badge{font-size:12px;padding:4px 10px;border-radius:999px;background:#161b26;color:#94a3b8;border:1px solid #262f42;}
  .card{background:#121621;border:1px solid #242b3d;border-radius:16px;padding:16px;margin-bottom:14px;}
  h2{margin:0 0 6px;font-size:16px;color:#00f2ea;}
  p{margin:0 0 10px;font-size:13px;color:#94a3b8;line-height:1.45;}
  input,textarea{width:100%;box-sizing:border-box;background:#090b10;color:#fff;border:1px solid #334155;border-radius:10px;padding:10px 12px;font-size:14px;margin-bottom:10px;}
  .row{display:flex;gap:8px;}
  .row input{flex:1;margin-bottom:0;}
  button{width:100%;padding:12px;border:0;border-radius:10px;background:#fe2c55;color:#fff;font-size:15px;font-weight:600;cursor:pointer;}
  .btn-cyan{background:#00b4d8;color:#041016;}
  .btn-sm{width:auto;padding:0 14px;white-space:nowrap;font-size:14px;}
  .grid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;margin-top:8px;}
  .btn-remote{background:#1c2333;border:1px solid #2e3850;color:#e2e8f0;font-size:13px;padding:11px 6px;}
  .msg{margin-top:8px;font-size:13px;color:#34d399;min-height:18px;}
</style>
</head>
<body>
  <div class="brand">
    <h1>抖视 DouTelly</h1>
    <span id="loginBadge" class="badge">检测登录态...</span>
  </div>

  <div class="card">
    <h2>🚀 抖音分享链接一键投屏电视</h2>
    <p>在手机抖音 App 点「分享 → 复制链接」，直接整段粘贴到下方，电视零风控秒播原画！</p>
    <textarea id="castText" rows="2" placeholder="粘贴抖音分享口令 / v.douyin.com 短链 / 视频链接..."></textarea>
    <button onclick="castVideo()">🚀 一键投屏到电视播放</button>
    <div id="castMsg" class="msg"></div>
  </div>

  <div class="card">
    <h2>🎬 大屏遥控 & 精选分区直达</h2>
    <div class="grid">
      <button class="btn-remote" onclick="act('prev')">⬆️ 上一条</button>
      <button class="btn-remote" onclick="act('play_pause')">⏯ 暂停/播</button>
      <button class="btn-remote" onclick="act('next')">⬇️ 下一条</button>
      <button class="btn-remote" onclick="act('recommend')">🔥 推荐流</button>
      <button class="btn-remote" onclick="act('live_hot')">🔴 热门直播</button>
      <button class="btn-remote" onclick="act('danmaku')">💬 弹幕开关</button>
      <button class="btn-remote" onclick="act('channel_300203')">📚 知识区</button>
      <button class="btn-remote" onclick="act('channel_300205')">🎮 游戏区</button>
      <button class="btn-remote" onclick="act('channel_300204')">🍜 美食区</button>
      <button class="btn-remote" onclick="act('channel_300206')">🎌 二次元</button>
      <button class="btn-remote" onclick="act('channel_300209')">🎵 音乐区</button>
      <button class="btn-remote" onclick="act('channel_300207')">⚽ 体育区</button>
    </div>
  </div>

  <div class="card">
    <h2>📱 手机短信一键登录电视</h2>
    <p>无需电脑、无需抓 Cookie，输入手机号自动触发电视端官方验证码登录。</p>
    <div class="row" style="margin-bottom:10px;">
      <input id="phone" type="tel" maxlength="11" placeholder="输入 11 位抖音手机号" />
      <button class="btn-cyan btn-sm" onclick="sendSms()">获取验证码</button>
    </div>
    <div class="row">
      <input id="code" type="number" maxlength="6" placeholder="输入收到的短信验证码" />
      <button class="btn-sm" onclick="verifySms()">一键登录</button>
    </div>
    <div id="smsMsg" class="msg"></div>
  </div>

<script>
async function refreshStatus(){
  try{
    const r=await fetch('/api/status');
    const d=await r.json();
    const el=document.getElementById('loginBadge');
    if(d.loggedIn){
      el.innerText='已登录：'+(d.nickname||'抖音账号');
      el.style.color='#34d399';
    }else{
      el.innerText='未登录（游客模式）';
    }
  }catch(e){}
}
async function castVideo(){
  const text=document.getElementById('castText').value.trim();
  if(!text){document.getElementById('castMsg').innerText='请先粘贴抖音分享链接';return;}
  document.getElementById('castMsg').innerText='正在解析并推送到电视...';
  const r=await fetch('/api/cast',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({text})});
  const d=await r.json();
  document.getElementById('castMsg').innerText=d.msg;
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
}
refreshStatus();
setInterval(refreshStatus, 5000);
</script>
</body>
</html>
""".trimIndent()
}
