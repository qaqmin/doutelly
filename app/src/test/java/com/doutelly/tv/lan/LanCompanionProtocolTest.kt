package com.doutelly.tv.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanCompanionProtocolTest {

    @Test
    fun extractJsonFieldReadsTrimmedValuesSafely() {
        val body = """{"keyword": "  黑神话悟空  ", "action": "vol_up"}"""
        assertEquals("黑神话悟空", LanCompanionProtocol.extractJsonField(body, "keyword"))
        assertEquals("vol_up", LanCompanionProtocol.extractJsonField(body, "action"))
        assertEquals("", LanCompanionProtocol.extractJsonField(body, "missing"))
        assertEquals("", LanCompanionProtocol.extractJsonField("{bad", "action"))
    }

    @Test
    fun remoteActionAllowlistValidatesStandardAndChannelActions() {
        assertTrue(LanCompanionProtocol.isValidRemoteAction("play_pause"))
        assertTrue(LanCompanionProtocol.isValidRemoteAction("vol_up"))
        assertTrue(LanCompanionProtocol.isValidRemoteAction("live_line"))
        assertTrue(LanCompanionProtocol.isValidRemoteAction("channel_300205"))
        assertFalse(LanCompanionProtocol.isValidRemoteAction(""))
        assertFalse(LanCompanionProtocol.isValidRemoteAction("drop_table"))
    }
}
