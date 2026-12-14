package com.sparkkeeper.android.douyin

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

const val DOUYIN_ORIGIN = "https://www.douyin.com"
const val DOUYIN_IM_ORIGIN = "https://imapi.douyin.com"
const val DEFAULT_DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

const val STREAK_REQUIRED_MESSAGE = "仅支持向已有火花或处于恢复期内的会话发送"
const val DEFAULT_GREETING = "续个火花，记得开心～"
const val MAX_CUSTOM_MESSAGE_LENGTH = 200

val SESSION_COOKIE_NAMES = setOf("sessionid", "sessionid_ss", "sid_tt")

class NotLoggedInException(message: String) : Exception(message)

class ImApiException(
    message: String,
    val halt: Boolean = false,
    val retryable: Boolean = false,
    val uncertain: Boolean = false,
    val failureCode: String = "",
) : Exception(message)

data class DouyinCookie(
    val name: String,
    val value: String,
    val domain: String = ".douyin.com",
    val path: String = "/",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("value", value)
        put("domain", domain)
        put("path", path)
    }

    companion object {
        fun fromJson(obj: JSONObject): DouyinCookie = DouyinCookie(
            name = obj.optString("name", ""),
            value = obj.optString("value", ""),
            domain = obj.optString("domain", ".douyin.com"),
            path = obj.optString("path", "/"),
        )
    }
}

data class TicketProtect(
    val ticket: String,
    val tsSign: String,
    val clientCert: String,
) {
    val isComplete: Boolean
        get() = ticket.isNotBlank() && tsSign.isNotBlank() && clientCert.isNotBlank()

    fun toJson(): JSONObject = JSONObject().apply {
        put("ticket", ticket)
        put("ts_sign", tsSign)
        put("client_cert", clientCert)
    }

    companion object {
        fun fromJson(obj: JSONObject?): TicketProtect {
            if (obj == null) return TicketProtect("", "", "")
            return TicketProtect(
                ticket = obj.optString("ticket", ""),
                tsSign = obj.optString("ts_sign", ""),
                clientCert = obj.optString("client_cert", ""),
            )
        }
    }
}

data class ProtocolMeta(
    val sdkVersion: String = "0.1.8",
    val buildNumber: String = "0d50935:feat/pc-im-groupB",
    val authType: Int = 4,
    val identitySecurityToken: String = "",
    val identitySecurityDeviceId: String = "",
    val identitySecurityAid: String = "6383",
    val identityTokenObtainedAtSec: Long = 0L,
) {
    fun needsIdentityRefresh(nowEpochSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        if (identitySecurityToken.isBlank() || identitySecurityDeviceId.isBlank()) return true
        if (identityTokenObtainedAtSec <= 0L) return true
        val age = nowEpochSec - identityTokenObtainedAtSec
        return age < 0L || age >= 14 * 60L
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("sdk_version", sdkVersion)
        put("build_number", buildNumber)
        put("auth_type", authType)
        put("identity_security_token", identitySecurityToken)
        put("identity_security_device_id", identitySecurityDeviceId)
        put("identity_security_aid", identitySecurityAid)
        put("identity_token_obtained_at", identityTokenObtainedAtSec)
    }

    companion object {
        fun fromJson(obj: JSONObject?): ProtocolMeta {
            if (obj == null) return ProtocolMeta()
            return ProtocolMeta(
                sdkVersion = obj.optString("sdk_version", "0.1.8").ifBlank { "0.1.8" },
                buildNumber = obj.optString("build_number", "0d50935:feat/pc-im-groupB")
                    .ifBlank { "0d50935:feat/pc-im-groupB" },
                authType = obj.optInt("auth_type", 4),
                identitySecurityToken = obj.optString("identity_security_token", ""),
                identitySecurityDeviceId = obj.optString("identity_security_device_id", ""),
                identitySecurityAid = obj.optString("identity_security_aid", "6383").ifBlank { "6383" },
                identityTokenObtainedAtSec = obj.optLong("identity_token_obtained_at", 0L),
            )
        }
    }
}

data class DouyinSession(
    val uid: String,
    val nickname: String,
    val cookies: List<DouyinCookie>,
    val protect: TicketProtect,
    val privateKeyPem: String,
    val serverCert: String,
    val userAgent: String = DEFAULT_DESKTOP_UA,
    val protocol: ProtocolMeta = ProtocolMeta(),
) {
    val hasSessionCookie: Boolean
        get() = cookies.any { it.name in SESSION_COOKIE_NAMES && it.value.isNotBlank() }

    val hasSendKeys: Boolean
        get() = privateKeyPem.isNotBlank() && protect.isComplete

    fun requireSendKeys() {
        if (!hasSessionCookie) {
            throw NotLoggedInException("登录凭据缺失或已失效，请重新登录抖音")
        }
        if (!hasSendKeys) {
            throw NotLoggedInException("已登录但缺少私信签名凭据，请重新登录抖音")
        }
    }

    fun cookieHeaderValue(): String {
        val merged = LinkedHashMap<String, String>()
        for (c in cookies) {
            if (c.name.isNotBlank() && c.value.isNotBlank()) {
                merged[c.name] = c.value
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun cookieValue(name: String): String =
        cookies.lastOrNull { it.name == name && it.value.isNotBlank() }?.value.orEmpty()

    fun bindingHash(): String {
        val parts = cookies
            .filter { it.name in SESSION_COOKIE_NAMES && it.value.isNotBlank() }
            .sortedWith(compareBy({ it.domain }, { it.name }, { it.value }))
            .joinToString("|") { "${it.domain}:${it.name}=${it.value}" }
        val digest = MessageDigest.getInstance("SHA-256").digest(parts.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun toJsonString(): String = JSONObject().apply {
        put("uid", uid)
        put("nickname", nickname)
        put("cookies", JSONArray().apply { cookies.forEach { put(it.toJson()) } })
        put("protect", protect.toJson())
        put("private_key_pem", privateKeyPem)
        put("server_cert", serverCert)
        put("user_agent", userAgent)
        put("protocol", protocol.toJson())
    }.toString()

    companion object {
        fun fromJsonString(raw: String): DouyinSession {
            val obj = JSONObject(raw)
            val cookiesArr = obj.optJSONArray("cookies") ?: JSONArray()
            val cookies = buildList {
                for (i in 0 until cookiesArr.length()) {
                    add(DouyinCookie.fromJson(cookiesArr.getJSONObject(i)))
                }
            }
            return DouyinSession(
                uid = obj.optString("uid", ""),
                nickname = obj.optString("nickname", ""),
                cookies = cookies,
                protect = TicketProtect.fromJson(obj.optJSONObject("protect")),
                privateKeyPem = obj.optString("private_key_pem", ""),
                serverCert = obj.optString("server_cert", ""),
                userAgent = obj.optString("user_agent", DEFAULT_DESKTOP_UA).ifBlank { DEFAULT_DESKTOP_UA },
                protocol = ProtocolMeta.fromJson(obj.optJSONObject("protocol")),
            )
        }
    }
}

data class StreakInfo(
    val days: Int,
    val active: Boolean,
    val validUntilSec: Long,
    val state: Int, // 1=LIGHT, 2=GRAY, 3=RECOVER, 0/other=none
) {
    val isRecoverable: Boolean get() = active && state == 3
}

data class DouyinConversation(
    val uid: String,
    val conversationId: String,
    val conversationShortId: String,
    val ticket: String,
    val name: String = "",
    val streakDays: Int = 0,
    val secUid: String = "",
    val conversationType: Int = 1, // 1=private, 2=group
    val streakActive: Boolean = false,
    val streakValidUntilSec: Long = 0L,
    val inboxType: Int = 0,
    val streakState: Int = 0,
) {
    val isGroup: Boolean get() = conversationType == 2
    val isRecoverable: Boolean get() = streakActive && streakState == 3
}

data class SendOutcome(
    val targetName: String,
    val ok: Boolean,
    val detail: String,
    val latencyMs: Long = 0L,
    val message: String = "",
    val clientMessageId: String = "",
    val serverMessageId: String = "",
    val uncertain: Boolean = false,
    val halt: Boolean = false,
    val retryable: Boolean = false,
    val failureCode: String = "",
)
