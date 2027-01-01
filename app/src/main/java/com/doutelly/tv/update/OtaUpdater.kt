package com.doutelly.tv.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class OtaReleaseInfo(
    val tagName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val apkSizeBytes: Long,
    val htmlUrl: String
)

object OtaVersionHelper {
    val DOMESTIC_MIRROR_PREFIXES = listOf(
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://mirror.ghproxy.com/"
    )

    fun parseSemVer(raw: String): List<Int> {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        if (cleaned.isBlank()) return listOf(0, 0, 0)
        val nums = cleaned.split(".").map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
        return when {
            nums.size >= 3 -> nums.take(3)
            nums.size == 2 -> listOf(nums[0], nums[1], 0)
            nums.size == 1 -> listOf(nums[0], 0, 0)
            else -> listOf(0, 0, 0)
        }
    }

    /** Returns > 0 if latest > current, 0 if equal, < 0 if latest < current. */
    fun compareVersions(latest: String, current: String): Int {
        val a = parseSemVer(latest)
        val b = parseSemVer(current)
        for (i in 0 until 3) {
            if (a[i] != b[i]) return a[i].compareTo(b[i])
        }
        return 0
    }

    fun isNewerVersion(latest: String, current: String): Boolean =
        compareVersions(latest, current) > 0

    fun buildDownloadCandidates(directGithubUrl: String): List<String> {
        if (directGithubUrl.isBlank()) return emptyList()
        val out = linkedSetOf<String>()
        if (directGithubUrl.startsWith("https://github.com/")) {
            DOMESTIC_MIRROR_PREFIXES.forEach { prefix ->
                out.add("$prefix$directGithubUrl")
            }
        }
        out.add(directGithubUrl)
        return out.toList()
    }

    fun parseLatestReleaseJson(rawJson: String): OtaReleaseInfo? {
        if (rawJson.isBlank() || !rawJson.trimStart().startsWith("{")) return null
        return try {
            val obj = JsonParser.parseString(rawJson).asJsonObject
            val tag = obj.get("tag_name")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            if (tag.isBlank()) return null
            val notes = obj.get("body")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
            val htmlUrl = obj.get("html_url")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                .ifBlank { "https://github.com/qaqmin/doutelly/releases/latest" }
            var apkUrl = ""
            var apkName = "DouTelly-$tag.apk"
            var apkSize = 0L
            val assets = obj.getAsJsonArray("assets")
            if (assets != null) {
                for (el in assets) {
                    if (!el.isJsonObject) continue
                    val asset = el.asJsonObject
                    val name = asset.get("name")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    val url = asset.get("browser_download_url")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("http")) {
                        apkUrl = url
                        apkName = name
                        apkSize = asset.get("size")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                        if (name.contains("universal", ignoreCase = true) || name.contains("release", ignoreCase = true)) {
                            break
                        }
                    }
                }
            }
            OtaReleaseInfo(
                tagName = tag,
                releaseNotes = notes,
                apkDownloadUrl = apkUrl,
                apkFileName = apkName,
                apkSizeBytes = apkSize,
                htmlUrl = htmlUrl
            )
        } catch (_: Exception) {
            null
        }
    }
}

object OtaUpdater {
    private const val TAG = "DouTellyOTA"
    private const val RELEASE_API_URL = "https://api.github.com/repos/qaqmin/doutelly/releases/latest"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchLatestRelease(): Result<OtaReleaseInfo> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(RELEASE_API_URL)
                .header("User-Agent", "DouTelly-TV")
                .header("Accept", "application/vnd.github+json")
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful || body.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
                }
                val info = OtaVersionHelper.parseLatestReleaseJson(body)
                    ?: return@withContext Result.failure(IllegalStateException("无法解析版本信息"))
                Result.success(info)
            }
        } catch (e: Exception) {
            Log.w(TAG, "fetchLatestRelease failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun downloadApkWithMirrors(
        context: Context,
        release: OtaReleaseInfo,
        onProgress: (percent: Int, sourceLabel: String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val candidates = OtaVersionHelper.buildDownloadCandidates(release.apkDownloadUrl)
        if (candidates.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("该版本暂未附带 APK 文件"))
        }
        val otaDir = File(context.cacheDir, "ota").apply { mkdirs() }
        // Clean stale APKs before downloading
        otaDir.listFiles()?.forEach { runCatching { it.delete() } }
        val targetFile = File(otaDir, release.apkFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))

        var lastError: Exception? = null
        for ((idx, url) in candidates.withIndex()) {
            val label = when {
                url.contains("gh-proxy.com") -> "国内加速节点 #1"
                url.contains("ghfast.top") -> "国内加速节点 #2"
                url.contains("mirror.ghproxy.com") -> "国内加速节点 #3"
                else -> "GitHub 直连"
            }
            Log.i(TAG, "Trying OTA download [$idx] $label: $url")
            onProgress(0, label)
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "DouTelly-TV")
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw IllegalStateException("空响应体")
                    val total = body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes
                    body.byteStream().use { input ->
                        FileOutputStream(targetFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastPct = -1
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0L) {
                                    val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress(pct, label)
                                    }
                                }
                            }
                        }
                    }
                    if (targetFile.length() < 100_000L) {
                        throw IllegalStateException("下载文件过小，可能被镜像拦截")
                    }
                    onProgress(100, label)
                    return@withContext Result.success(targetFile)
                }
            } catch (e: Exception) {
                Log.w(TAG, "OTA download failed on $label: ${e.message}")
                lastError = e
                runCatching { targetFile.delete() }
            }
        }
        Result.failure(lastError ?: IllegalStateException("所有下载线路均失败"))
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        return try {
            val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            } else {
                Uri.fromFile(apkFile)
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "installApk failed: ${e.message}")
            false
        }
    }
}
