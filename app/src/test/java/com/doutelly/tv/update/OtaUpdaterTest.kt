package com.doutelly.tv.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaUpdaterTest {

    @Test
    fun semVerComparisonWorksForTagsAndPreReleases() {
        assertTrue(OtaVersionHelper.isNewerVersion("v1.6.0", "1.5.0"))
        assertTrue(OtaVersionHelper.isNewerVersion("v2.0.0", "v1.9.9"))
        assertFalse(OtaVersionHelper.isNewerVersion("v1.6.0", "1.6.0"))
        assertFalse(OtaVersionHelper.isNewerVersion("v1.5.9", "1.6.0"))
        assertEquals(listOf(1, 6, 0), OtaVersionHelper.parseSemVer("v1.6.0-beta1"))
    }

    @Test
    fun buildDownloadCandidatesPrependsDomesticMirrorsBeforeDirectUrl() {
        val direct = "https://github.com/qaqmin/doutelly/releases/download/v1.6.0/DouTelly-v1.6.0.apk"
        val candidates = OtaVersionHelper.buildDownloadCandidates(direct)
        assertTrue(candidates.size >= 4)
        assertTrue(candidates[0].startsWith("https://gh-proxy.com/"))
        assertEquals(direct, candidates.last())
    }

    @Test
    fun parseLatestReleaseJsonExtractsApkAsset() {
        val json = """
            {
              "tag_name": "v1.6.0",
              "body": "全新客厅多账号与低内存优化",
              "html_url": "https://github.com/qaqmin/doutelly/releases/tag/v1.6.0",
              "assets": [
                {
                  "name": "DouTelly-v1.6.0-release.apk",
                  "size": 12345678,
                  "browser_download_url": "https://github.com/qaqmin/doutelly/releases/download/v1.6.0/DouTelly-v1.6.0-release.apk"
                }
              ]
            }
        """.trimIndent()
        val info = OtaVersionHelper.parseLatestReleaseJson(json)
        assertNotNull(info)
        assertEquals("v1.6.0", info!!.tagName)
        assertEquals("DouTelly-v1.6.0-release.apk", info.apkFileName)
        assertEquals(12345678L, info.apkSizeBytes)
        assertTrue(info.apkDownloadUrl.endsWith(".apk"))
    }
}
