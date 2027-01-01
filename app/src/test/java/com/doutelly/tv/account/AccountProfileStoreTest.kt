package com.doutelly.tv.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountProfileStoreTest {

    @Test
    fun upsertEncodeDecodeRenameAndRemoveRoundTrip() {
        val (list1, p1) = AccountProfileCodec.upsert(
            existing = emptyList(),
            uid = "u_101",
            secUid = "sec_101",
            nickname = "爸爸",
            cookie = "sessionid=aaa;",
            nowMs = 1000L
        )
        assertEquals(1, list1.size)
        assertEquals("爸爸", p1.label)

        val (list2, _) = AccountProfileCodec.upsert(
            existing = list1,
            uid = "u_202",
            secUid = "sec_202",
            nickname = "妈妈",
            cookie = "sessionid=bbb;",
            nowMs = 2000L
        )
        assertEquals(2, list2.size)
        assertEquals("妈妈", list2[0].label)

        // Updating u_101 updates cookie & timestamp without duplicating
        val (list3, updatedP1) = AccountProfileCodec.upsert(
            existing = list2,
            uid = "u_101",
            secUid = "sec_101",
            nickname = "爸爸",
            cookie = "sessionid=aaa_new;",
            nowMs = 3000L
        )
        assertEquals(2, list3.size)
        assertEquals("sessionid=aaa_new;", updatedP1.cookie)
        assertEquals("u_101", list3[0].uid)

        val renamed = AccountProfileCodec.rename(list3, p1.id, "客厅主号")
        val json = AccountProfileCodec.encode(renamed)
        val decoded = AccountProfileCodec.decode(json)
        assertEquals(2, decoded.size)
        assertEquals("客厅主号", decoded.first { it.id == p1.id }.label)

        val afterRemove = AccountProfileCodec.remove(decoded, p1.id)
        assertEquals(1, afterRemove.size)
        assertEquals("u_202", afterRemove[0].uid)
    }

    @Test
    fun decodeHandlesInvalidOrEmptyJsonGracefully() {
        assertTrue(AccountProfileCodec.decode(null).isEmpty())
        assertTrue(AccountProfileCodec.decode("not json").isEmpty())
    }
}
