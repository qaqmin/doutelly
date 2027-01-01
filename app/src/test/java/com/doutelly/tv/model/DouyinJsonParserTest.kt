package com.doutelly.tv.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DouyinJsonParserTest {

    @Test
    fun parseFeedVideos_parsesAwemeListAndOrdersUrls() {
        val json = """
            {
              "aweme_list": [
                {
                  "aweme_id": "7312345678901234567",
                  "desc": "全志盒子测试视频",
                  "create_time": 1700000000,
                  "author": {"nickname": "测试作者", "uid": "1001", "sec_uid": "MS4wLjAB_abc"},
                  "statistics": {"digg_count": 12500, "comment_count": 320, "collect_count": 88, "share_count": 45},
                  "video": {
                    "width": 1920,
                    "height": 1080,
                    "duration": 65000,
                    "play_addr": {
                      "uri": "v0200fg10000testuri",
                      "url_list": ["https://cdn.example.com/fallback1.mp4", "https://www.douyin.com/aweme/v1/play/?video_id=abc"]
                    },
                    "cover": {"url_list": ["https://img.example.com/c.jpg"]}
                  }
                }
              ]
            }
        """.trimIndent()

        val list = DouyinJsonParser.parseFeedVideos(json)
        assertEquals(1, list.size)
        val v = list[0]
        assertEquals("7312345678901234567", v.awemeId)
        assertEquals("测试作者", v.authorName)
        assertTrue(v.isHorizontal)
        assertEquals(65000L, v.durationMs)
        assertEquals("https://img.example.com/c.jpg", v.coverUrl)

        val urls1080 = v.buildPlayUrls(prefer1080p = true)
        assertTrue(urls1080.first().contains("ratio=1080p"))
        val urls720 = v.buildPlayUrls(prefer1080p = false)
        assertTrue(urls720.first().contains("ratio=720p"))
    }

    @Test
    fun parseLiveRooms_ranksFlvBeforeHlsAndBuildsNamedLines() {
        val json = """
            {
              "data": {
                "data": [
                  {
                    "web_rid": "998877",
                    "room": {
                      "id_str": "770011",
                      "title": "王者巅峰赛直播",
                      "owner": {"nickname": "主播A"},
                      "room_view_stats": {"display_short": "2.4万", "display_value": 24000},
                      "stream_url": {
                        "flv_pull_url": {
                          "ORIGIN": "https://live.example.com/origin.flv",
                          "FULL_HD1": "https://live.example.com/fhd.flv"
                        },
                        "hls_pull_url_map": {
                          "ORIGIN": "https://live.example.com/origin.m3u8"
                        }
                      }
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val rooms = DouyinJsonParser.parseLiveRooms(json)
        assertEquals(1, rooms.size)
        val r = rooms[0]
        assertEquals("998877", r.webRid)
        assertEquals(24000L, r.userCount)
        val lines = r.buildStreamLines(prefer1080p = true)
        assertEquals(3, lines.size)
        assertEquals("原画·FLV", lines[0].label)
        assertEquals("蓝光·FLV", lines[1].label)
        assertEquals("原画·HLS", lines[2].label)
    }

    @Test
    fun parseComments_extractsReplyCountAndBadges() {
        val json = """
            {
              "comments": [
                {
                  "cid": "c_100",
                  "text": "这画质在电视上太爽了",
                  "digg_count": 560,
                  "ip_label": "浙江",
                  "reply_comment_total": 12,
                  "is_author_digged": 1,
                  "user": {"nickname": "客厅玩家"}
                }
              ]
            }
        """.trimIndent()

        val list = DouyinJsonParser.parseComments(json)
        assertEquals(1, list.size)
        assertEquals("c_100", list[0].cid)
        assertEquals(12L, list[0].replyCount)
        assertEquals("作者赞过", list[0].labelText)
        assertFalse(list[0].isReply)

        val replies = DouyinJsonParser.parseComments(json, asReplies = true)
        assertTrue(replies[0].isReply)
    }

    @Test
    fun parseDanmakuList_sortsByOffset() {
        val json = """
            {
              "danmaku_list": [
                {"danmaku_id": "2", "text": "后一条", "offset_time": 8000},
                {"danmaku_id": "1", "text": "前一条", "offset_time": 2000}
              ]
            }
        """.trimIndent()
        val list = DouyinJsonParser.parseDanmakuList(json)
        assertEquals(2, list.size)
        assertEquals("前一条", list[0].text)
        assertEquals("后一条", list[1].text)
    }

    @Test
    fun extractDirectAwemeId_andFormattingHelpers() {
        assertEquals(
            "7355667788990011223",
            DouyinJsonParser.extractDirectAwemeId("https://www.douyin.com/video/7355667788990011223?foo=bar")
        )
        assertEquals(
            "7355667788990011223",
            DouyinJsonParser.extractDirectAwemeId("https://www.douyin.com/?modal_id=7355667788990011223")
        )
        assertEquals(
            "7355667788990011223",
            DouyinJsonParser.extractDirectAwemeId("纯ID 7355667788990011223 复制")
        )
        assertEquals(
            "https://v.douyin.com/iTestAbc/",
            DouyinJsonParser.extractFirstHttpUrl("0.25 复制打开抖音 https://v.douyin.com/iTestAbc/ 看看")
        )
        assertEquals(150_000L, DouyinJsonParser.parseViewerString("15万+"))
        assertEquals("1.5万", DouyinJsonParser.formatCount(15_000L))
        assertEquals("02:05", DouyinJsonParser.formatTime(125_000L))
    }
}
