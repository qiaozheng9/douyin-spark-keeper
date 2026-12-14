package com.sparkkeeper.android.douyin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreakAndConversationTest {
    @Test
    fun allowsActiveAndRecoverableStreaksButRejectsExtinguished() {
        val now = 1_750_000_000L
        val activeExt = mapOf(
            "a:consecutive_chat_data" to """{"flame_infos":[{"start":1749900000,"end":1750100000,"days":42,"state":1}]}""",
        )
        val active = DouyinImClient.parseStreakInfo(activeExt, now)
        assertTrue(active.active)
        assertEquals(42, active.days)
        assertFalse(active.isRecoverable)

        val recoverExt = mapOf(
            "a:consecutive_chat_data" to """{"flame_infos":[{"start":1749900000,"end":1750100000,"days":18,"state":3}]}""",
        )
        val recover = DouyinImClient.parseStreakInfo(recoverExt, now)
        assertTrue(recover.active)
        assertTrue(recover.isRecoverable)
        assertEquals(18, recover.days)

        val deadExt = mapOf(
            "a:consecutive_chat_data" to """{"flame_infos":[{"start":1749900000,"end":1750100000,"days":99,"state":4}]}""",
        )
        val dead = DouyinImClient.parseStreakInfo(deadExt, now)
        assertFalse(dead.active)

        val expiredExt = mapOf(
            "a:consecutive_chat_data" to """{"flame_infos":[{"start":1749000000,"end":1749999999,"days":99,"state":1}]}""",
        )
        val expired = DouyinImClient.parseStreakInfo(expiredExt, now)
        assertFalse(expired.active)
    }

    @Test
    fun parsesPrivateAndGroupConversationsAndHonorsSwitchOff() {
        val now = 1_750_000_000L
        val flameJson = """{"flame_infos":[{"start":1749900000,"end":1750100000,"days":12,"state":2}]}"""

        val core = listOf(
            WireProtobuf.blob(5, "周末骑行群"),
            WireProtobuf.blob(11, listOf(WireProtobuf.blob(1, "a:consecutive_chat_data"), WireProtobuf.blob(2, flameJson))),
        )
        val groupBytes = WireProtobuf.encode(
            listOf(
                WireProtobuf.blob(1, "0:2:987654"),
                WireProtobuf.integer(2, 987654L),
                WireProtobuf.integer(3, 2),
                WireProtobuf.blob(4, "ticket_abc"),
                WireProtobuf.integer(8, 1),
                WireProtobuf.integer(9, 0),
                WireProtobuf.blob(50, core),
            ),
        )
        val group = DouyinImClient.parseConversation(groupBytes, ownUid = "1001", nowSec = now)
        assertNotNull(group)
        assertEquals("group:987654", group!!.uid)
        assertEquals("周末骑行群", group.name)
        assertTrue(group.isGroup)
        assertTrue(group.streakActive)
        assertEquals(12, group.streakDays)

        // Setting switch_off = 1 must disable streak
        val settingOff = listOf(
            WireProtobuf.blob(9, listOf(WireProtobuf.blob(1, "a:consecutive_conv_switch_off"), WireProtobuf.blob(2, "1"))),
        )
        val switchedOffBytes = WireProtobuf.encode(
            listOf(
                WireProtobuf.blob(1, "0:1:1001:2002"),
                WireProtobuf.integer(2, 77777L),
                WireProtobuf.integer(3, 1),
                WireProtobuf.blob(4, "ticket_xyz"),
                WireProtobuf.integer(8, 1),
                WireProtobuf.integer(9, 0),
                WireProtobuf.blob(50, core),
                WireProtobuf.blob(51, settingOff),
            ),
        )
        val friend = DouyinImClient.parseConversation(switchedOffBytes, ownUid = "1001", nowSec = now)
        assertNotNull(friend)
        assertEquals("2002", friend!!.uid)
        assertFalse(friend.streakActive)
    }

    @Test
    fun extractsCredentialsFromWrappedLocalStorageJson() {
        val innerProtect = JSONObject().apply {
            put("ticket", "hash.t1")
            put("ts_sign", "ts.2.sig")
            put("client_cert", "pub.AAAA")
        }.toString()
        val wrappedProtect = JSONObject().put("data", innerProtect).toString()

        val payload = JSONObject().apply {
            put("user_info", JSONObject().put("uid", "123456").put("nickname", "小明").toString())
            put("web_protect", wrappedProtect)
            put("crypt_sdk", JSONObject().put("data", JSONObject().put("ec_privateKey", "PEM_KEY")).toString())
            put("server_cert", JSONObject().put("cert", "pub.BBBB").toString())
        }.toString()

        val cookies = WebViewCredentialExtractor.parseCookieHeader("sessionid=sess123; ttwid=tw1")
        val result = WebViewCredentialExtractor.extract(cookies, payload)
        assertTrue(result.hasSessionCookie)
        assertTrue(result.hasSigningKeys)
        assertNotNull(result.session)
        assertEquals("123456", result.session!!.uid)
        assertEquals("小明", result.session!!.nickname)
        assertEquals("hash.t1", result.session!!.protect.ticket)
        assertEquals("PEM_KEY", result.session!!.privateKeyPem)

        // Missing session cookie must not produce a valid session
        val noSession = WebViewCredentialExtractor.extract(emptyList(), payload)
        assertNull(noSession.session)
    }
}
