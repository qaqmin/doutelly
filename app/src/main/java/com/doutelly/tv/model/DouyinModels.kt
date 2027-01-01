package com.doutelly.tv.model

import android.graphics.Color
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class DouyinVideo(
    val awemeId: String,
    val desc: String,
    val authorName: String,
    val authorUid: String,
    val authorSecUid: String,
    val diggCount: Long,
    val commentCount: Long,
    val collectCount: Long,
    val shareCount: Long,
    val durationMs: Long,
    val videoUri: String,
    val coverUrl: String,
    val fallbackUrls: List<String>,
    val width: Int,
    val height: Int,
    val createTime: Long
) {
    val isHorizontal: Boolean get() = width > height && width > 0

    fun buildPlayUrls(prefer1080p: Boolean): List<String> {
        val ratio = if (prefer1080p) "1080p" else "720p"
        val out = linkedSetOf<String>()
        if (videoUri.isNotBlank() && !videoUri.startsWith("http")) {
            out.add("https://www.douyin.com/aweme/v1/play/?video_id=$videoUri&ratio=$ratio&line=0")
            out.add("https://aweme.snssdk.com/aweme/v1/play/?video_id=$videoUri&ratio=$ratio&line=0")
        }
        fallbackUrls.filter { it.contains("/aweme/v1/play") }.forEach { out.add(it) }
        fallbackUrls.filterNot { it.contains("/aweme/v1/play") }.forEach { out.add(it) }
        return out.toList()
    }
}

data class LiveStreamLine(
    val label: String,
    val url: String
)

data class DouyinLiveRoom(
    val roomId: String,
    val webRid: String,
    val title: String,
    val anchorName: String,
    val userCount: Long,
    val userCountStr: String,
    val coverUrl: String,
    val hlsUrls: Map<String, String>,
    val flvUrls: Map<String, String>
) {
    fun buildStreamLines(prefer1080p: Boolean): List<LiveStreamLine> {
        val order = if (prefer1080p) {
            listOf("ORIGIN", "FULL_HD1", "HD1", "SD1", "SD2")
        } else {
            listOf("FULL_HD1", "ORIGIN", "HD1", "SD1", "SD2")
        }
        val labelMap = mapOf(
            "ORIGIN" to "原画",
            "FULL_HD1" to "蓝光",
            "HD1" to "超清",
            "SD1" to "高清",
            "SD2" to "标清",
            "DEFAULT" to "默认"
        )
        val seen = hashSetOf<String>()
        val lines = mutableListOf<LiveStreamLine>()

        fun addLine(key: String, proto: String, url: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http") || !seen.add(url)) return
            val nice = labelMap[key] ?: key
            lines.add(LiveStreamLine("$nice·$proto", url))
        }

        order.forEach { k -> addLine(k, "FLV", flvUrls[k]) }
        order.forEach { k -> addLine(k, "HLS", hlsUrls[k]) }
        flvUrls.forEach { (k, u) -> addLine(k, "FLV", u) }
        hlsUrls.forEach { (k, u) -> addLine(k, "HLS", u) }
        return lines
    }

    fun buildStreamUrls(prefer1080p: Boolean): List<String> =
        buildStreamLines(prefer1080p).map { it.url }
}

data class DouyinDanmaku(
    val id: String,
    val text: String,
    val offsetMs: Long,
    val color: Int = Color.WHITE
)

data class DouyinComment(
    val cid: String,
    val userName: String,
    val text: String,
    val diggCount: Long,
    val ipLabel: String,
    val replyCount: Long = 0L,
    val createTime: Long = 0L,
    val labelText: String = "",
    val isReply: Boolean = false
)

data class DouyinUserInfo(
    val isLoggedIn: Boolean,
    val nickname: String = "",
    val uid: String = "",
    val secUid: String = "",
    val uniqueId: String = ""
)

data class QrCodeSession(
    val ok: Boolean,
    val token: String = "",
    val qrUrl: String = "",
    val qrBase64: String = "",
    val errorMsg: String = "",
    val expireTimeMs: Long = 0L
)

data class QrPollStatus(
    val status: String,
    val redirectUrl: String = "",
    val message: String = ""
)

object DouyinJsonParser {

    private val VIDEO_PATH_ID_REGEX = Regex("(?:video|note)/(\\d{15,22})")
    private val MODAL_ID_REGEX = Regex("modal_id=(\\d{15,22})")
    private val BARE_ID_REGEX = Regex("\\b(\\d{18,20})\\b")
    private val URL_REGEX = Regex("https?://[\\w./?&=_%#-]+")

    fun extractDirectAwemeId(text: String): String {
        if (text.isBlank()) return ""
        return VIDEO_PATH_ID_REGEX.find(text)?.groupValues?.getOrNull(1).orEmpty()
            .ifBlank { MODAL_ID_REGEX.find(text)?.groupValues?.getOrNull(1).orEmpty() }
            .ifBlank { BARE_ID_REGEX.find(text)?.groupValues?.getOrNull(1).orEmpty() }
    }

    fun extractFirstHttpUrl(text: String): String {
        if (text.isBlank()) return ""
        return URL_REGEX.find(text)?.value.orEmpty()
    }

    fun parseFeedVideos(rawJson: String): List<DouyinVideo> {
        if (rawJson.isBlank() || !rawJson.trimStart().startsWith("{")) return emptyList()
        return try {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val result = mutableListOf<DouyinVideo>()

            root.getAsJsonArray("aweme_list")?.forEach { el ->
                parseAwemeObject(el)?.let { result.add(it) }
            }
            if (result.isEmpty()) {
                root.getAsJsonArray("data")?.forEach { el ->
                    if (el.isJsonObject) {
                        val obj = el.asJsonObject
                        val aweme = obj.get("aweme_info") ?: obj.get("aweme") ?: obj
                        parseAwemeObject(aweme)?.let { result.add(it) }
                    }
                }
            }
            if (result.isEmpty()) {
                root.get("aweme_detail")?.let { el ->
                    parseAwemeObject(el)?.let { result.add(it) }
                }
            }
            result.distinctBy { it.awemeId }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseAwemeObject(el: JsonElement?): DouyinVideo? {
        if (el == null || !el.isJsonObject) return null
        val obj = el.asJsonObject
        val awemeId = obj.str("aweme_id")
        if (awemeId.isBlank()) return null

        val videoObj = obj.obj("video") ?: return null
        val playAddr = videoObj.obj("play_addr")
        val uri = playAddr?.str("uri").orEmpty()

        val coverUrl = extractFirstUrl(videoObj.obj("cover"))
            .ifBlank { extractFirstUrl(videoObj.obj("origin_cover")) }
            .ifBlank { extractFirstUrl(videoObj.obj("dynamic_cover")) }

        val urlList = mutableListOf<String>()
        playAddr?.getAsJsonArray("url_list")?.forEach { u ->
            val s = try { u.asString } catch (_: Exception) { "" }
            if (s.startsWith("http")) urlList.add(s)
        }
        videoObj.getAsJsonArray("bit_rate")?.forEach { br ->
            if (br.isJsonObject) {
                br.asJsonObject.obj("play_addr")?.getAsJsonArray("url_list")?.forEach { u ->
                    val s = try { u.asString } catch (_: Exception) { "" }
                    if (s.startsWith("http")) urlList.add(s)
                }
            }
        }
        if (uri.isBlank() && urlList.isEmpty()) return null

        val author = obj.obj("author")
        val stats = obj.obj("statistics")

        return DouyinVideo(
            awemeId = awemeId,
            desc = obj.str("desc").ifBlank { "无标题视频" },
            authorName = author?.str("nickname").orEmpty().ifBlank { "抖音用户" },
            authorUid = author?.str("uid").orEmpty(),
            authorSecUid = author?.str("sec_uid").orEmpty(),
            diggCount = stats?.lng("digg_count") ?: 0L,
            commentCount = stats?.lng("comment_count") ?: 0L,
            collectCount = stats?.lng("collect_count") ?: 0L,
            shareCount = stats?.lng("share_count") ?: 0L,
            durationMs = videoObj.lng("duration").let { if (it > 0) it else obj.lng("duration") },
            videoUri = uri,
            coverUrl = coverUrl,
            fallbackUrls = urlList.distinct(),
            width = videoObj.integer("width"),
            height = videoObj.integer("height"),
            createTime = obj.lng("create_time")
        )
    }

    fun parseLiveRooms(rawJson: String): List<DouyinLiveRoom> {
        if (rawJson.isBlank() || !rawJson.trimStart().startsWith("{")) return emptyList()
        return try {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val out = mutableListOf<DouyinLiveRoom>()
            val dataObj = root.obj("data")

            val candidates = listOfNotNull(
                dataObj?.arr("data"),
                dataObj?.arr("rooms"),
                dataObj?.arr("feed_items"),
                root.arr("data")
            )
            for (arr in candidates) {
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    parseSingleLiveItem(el.asJsonObject)?.let { out.add(it) }
                }
            }
            if (out.isEmpty() && dataObj != null) {
                parseSingleLiveItem(dataObj)?.let { out.add(it) }
            }
            out.distinctBy { it.roomId.ifBlank { it.webRid } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseSingleLiveItem(wrapper: JsonObject): DouyinLiveRoom? {
        val room = wrapper.obj("room") ?: wrapper.obj("data")?.obj("room") ?: wrapper
        val streamUrl = room.obj("stream_url") ?: return null

        val hlsMap = linkedMapOf<String, String>()
        streamUrl.obj("hls_pull_url_map")?.entrySet()?.forEach { (k, v) ->
            val s = try { v.asString } catch (_: Exception) { "" }
            if (s.startsWith("http")) hlsMap[k] = s
        }
        val singleHls = streamUrl.str("hls_pull_url")
        if (singleHls.startsWith("http") && hlsMap.isEmpty()) {
            hlsMap["DEFAULT"] = singleHls
        }

        val flvMap = linkedMapOf<String, String>()
        streamUrl.obj("flv_pull_url")?.entrySet()?.forEach { (k, v) ->
            val s = try { v.asString } catch (_: Exception) { "" }
            if (s.startsWith("http")) flvMap[k] = s
        }

        if (hlsMap.isEmpty() && flvMap.isEmpty()) return null

        val owner = room.obj("owner") ?: wrapper.obj("owner")
        val roomId = room.str("id_str").ifBlank { room.lng("id").takeIf { it > 0 }?.toString().orEmpty() }
        val webRid = wrapper.str("web_rid")
            .ifBlank { room.str("web_rid") }
            .ifBlank { owner?.str("web_rid").orEmpty() }
            .ifBlank { roomId }
        val title = room.str("title").ifBlank { "${owner?.str("nickname").orEmpty()}的直播间" }
        val anchorName = owner?.str("nickname").orEmpty().ifBlank { "抖音主播" }
        val viewStats = room.obj("room_view_stats")
        val rawStr = viewStats?.str("display_short").orEmpty()
            .ifBlank { room.str("user_count_str") }
            .ifBlank { room.obj("stats")?.str("user_count_str").orEmpty() }
        val numericCount = maxOf(
            room.lng("user_count"),
            viewStats?.lng("display_value") ?: 0L,
            room.obj("stats")?.lng("user_count") ?: 0L,
            parseViewerString(rawStr)
        )
        val userCountStr = rawStr.ifBlank {
            if (numericCount > 0L) formatCount(numericCount) else "直播中"
        }
        val coverUrl = extractFirstUrl(room.obj("cover"))
            .ifBlank { extractFirstUrl(owner?.obj("avatar_thumb")) }

        return DouyinLiveRoom(
            roomId = roomId,
            webRid = webRid,
            title = title,
            anchorName = anchorName,
            userCount = numericCount,
            userCountStr = userCountStr,
            coverUrl = coverUrl,
            hlsUrls = hlsMap,
            flvUrls = flvMap
        )
    }

    private fun extractFirstUrl(coverObj: JsonObject?): String {
        val arr = coverObj?.getAsJsonArray("url_list") ?: return ""
        for (el in arr) {
            val u = try { el.asString } catch (_: Exception) { "" }
            if (u.startsWith("http")) return u
        }
        return ""
    }

    fun parseDanmakuList(rawJson: String): List<DouyinDanmaku> {
        if (rawJson.isBlank() || !rawJson.trimStart().startsWith("{")) return emptyList()
        return try {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val arr = root.getAsJsonArray("danmaku_list")
                ?: root.getAsJsonArray("danmaku_info_list")
                ?: return emptyList()
            val out = mutableListOf<DouyinDanmaku>()
            for (el in arr) {
                if (!el.isJsonObject) continue
                val o = el.asJsonObject
                val text = o.str("text").trim()
                if (text.isBlank()) continue
                val offset = o.lng("offset_time").let { if (it > 0L) it else o.lng("offset") }
                val id = o.str("danmaku_id").ifBlank { "${offset}_${text.hashCode()}" }
                out.add(DouyinDanmaku(id = id, text = text, offsetMs = offset, color = Color.WHITE))
            }
            out.sortedBy { it.offsetMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseComments(rawJson: String, asReplies: Boolean = false): List<DouyinComment> {
        if (rawJson.isBlank() || !rawJson.trimStart().startsWith("{")) return emptyList()
        return try {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val list = mutableListOf<DouyinComment>()
            root.getAsJsonArray("comments")?.forEach { el ->
                if (!el.isJsonObject) return@forEach
                val obj = el.asJsonObject
                val text = obj.str("text")
                if (text.isNotBlank()) {
                    val label = obj.str("label_text").ifBlank {
                        if (obj.integer("is_author_digged") == 1) "作者赞过" else ""
                    }
                    list.add(
                        DouyinComment(
                            cid = obj.str("cid"),
                            userName = obj.obj("user")?.str("nickname").orEmpty().ifBlank { "热心网友" },
                            text = text,
                            diggCount = obj.lng("digg_count"),
                            ipLabel = obj.str("ip_label"),
                            replyCount = obj.lng("reply_comment_total"),
                            createTime = obj.lng("create_time"),
                            labelText = label,
                            isReply = asReplies
                        )
                    )
                }
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseViewerString(s: String): Long {
        if (s.isBlank()) return 0L
        val clean = s.replace("+", "").replace("人", "").replace("在线", "").trim()
        return try {
            when {
                clean.endsWith("亿") -> (clean.dropLast(1).toDouble() * 100_000_000.0).toLong()
                clean.endsWith("万") -> (clean.dropLast(1).toDouble() * 10_000.0).toLong()
                clean.endsWith("w", ignoreCase = true) -> (clean.dropLast(1).toDouble() * 10_000.0).toLong()
                else -> clean.filter { it.isDigit() }.toLongOrNull() ?: 0L
            }
        } catch (_: Exception) {
            0L
        }
    }

    fun formatCount(count: Long): String {
        return when {
            count >= 100_000_000 -> String.format("%.1f亿", count / 100_000_000.0)
            count >= 10_000 -> String.format("%.1f万", count / 10_000.0)
            else -> count.toString()
        }
    }

    fun formatTime(ms: Long): String {
        if (ms <= 0L) return "00:00"
        val totalSec = ms / 1000L
        val m = totalSec / 60L
        val s = totalSec % 60L
        return String.format("%02d:%02d", m, s)
    }

    private fun JsonObject.str(key: String): String {
        val el = get(key) ?: return ""
        return if (el.isJsonNull) "" else try { el.asString } catch (_: Exception) { "" }
    }

    private fun JsonObject.lng(key: String): Long {
        val el = get(key) ?: return 0L
        return if (el.isJsonNull) 0L else try { el.asLong } catch (_: Exception) { 0L }
    }

    private fun JsonObject.integer(key: String): Int {
        val el = get(key) ?: return 0
        return if (el.isJsonNull) 0 else try { el.asInt } catch (_: Exception) { 0 }
    }

    private fun JsonObject.obj(key: String): JsonObject? {
        val el = get(key) ?: return null
        return if (el.isJsonObject) el.asJsonObject else null
    }

    private fun JsonObject.arr(key: String): com.google.gson.JsonArray? {
        val el = get(key) ?: return null
        return if (el.isJsonArray) el.asJsonArray else null
    }
}
