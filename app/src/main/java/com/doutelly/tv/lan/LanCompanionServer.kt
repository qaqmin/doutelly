package com.doutelly.tv.lan

import android.util.Log
import com.google.gson.JsonParser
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
    private val onCookieReceived: (String) -> Unit,
    private val onSearchReceived: (String) -> Unit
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
                s.soTimeout = 5000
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

                val body = if (contentLength > 0 && contentLength < 256 * 1024) {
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
                    method == "POST" && path == "/api/cookie" -> {
                        val cookie = extractJsonField(body, "cookie")
                        if (cookie.isNotBlank()) {
                            onCookieReceived(cookie)
                            writeResponse(out, 200, "application/json; charset=utf-8", """{"ok":true,"msg":"Cookie 已推送到电视"}""")
                        } else {
                            writeResponse(out, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"Cookie 不能为空"}""")
                        }
                    }
                    method == "POST" && path == "/api/search" -> {
                        val kw = extractJsonField(body, "keyword")
                        if (kw.isNotBlank()) {
                            onSearchReceived(kw)
                            writeResponse(out, 200, "application/json; charset=utf-8", """{"ok":true,"msg":"已推送搜索: $kw"}""")
                        } else {
                            writeResponse(out, 400, "application/json; charset=utf-8", """{"ok":false,"msg":"关键词不能为空"}""")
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
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>抖视 DouTelly · 电视伴侣</title>
<style>
  body{margin:0;padding:18px;background:#0e0f14;color:#f3f4f6;font-family:-apple-system,BlinkMacSystemFont,sans-serif;}
  .card{background:#181a22;border:1px solid #2b2e3b;border-radius:14px;padding:16px;margin-bottom:16px;}
  h2{margin:0 0 8px;font-size:18px;color:#00f2ea;}
  p{margin:0 0 12px;font-size:13px;color:#9ca3af;line-height:1.5;}
  textarea,input{width:100%;box-sizing:border-box;background:#0f1118;color:#fff;border:1px solid #374151;border-radius:10px;padding:10px;font-size:14px;}
  button{width:100%;margin-top:10px;padding:12px;border:0;border-radius:10px;background:#fe2c55;color:#fff;font-size:15px;font-weight:600;}
  .btn2{background:#00b4d8;}
  .msg{margin-top:8px;font-size:13px;color:#34d399;}
</style>
</head>
<body>
  <div class="card">
    <h2>1. 手机推送抖音 Cookie（免电视滑块验证）</h2>
    <p>在电脑浏览器登录 www.douyin.com 后，按 F12 → Network 任意请求复制完整 Cookie（含 sessionid / ttwid / UIFID），粘贴到下方推送即可。</p>
    <textarea id="ck" rows="5" placeholder="粘贴完整抖音 Cookie..."></textarea>
    <button onclick="sendCookie()">一键推送登录态到电视</button>
    <div id="ckMsg" class="msg"></div>
  </div>
  <div class="card">
    <h2>2. 手机远程搜视频</h2>
    <input id="kw" type="text" placeholder="输入关键词，例如：风景 4K / 搞笑猫..." />
    <button class="btn2" onclick="sendSearch()">推送到电视搜索</button>
    <div id="kwMsg" class="msg"></div>
  </div>
<script>
async function sendCookie(){
  const cookie=document.getElementById('ck').value.trim();
  const r=await fetch('/api/cookie',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({cookie})});
  const d=await r.json();
  document.getElementById('ckMsg').innerText=d.msg;
}
async function sendSearch(){
  const keyword=document.getElementById('kw').value.trim();
  const r=await fetch('/api/search',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({keyword})});
  const d=await r.json();
  document.getElementById('kwMsg').innerText=d.msg;
}
</script>
</body>
</html>
""".trimIndent()
}
