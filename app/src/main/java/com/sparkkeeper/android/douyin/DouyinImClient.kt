package com.sparkkeeper.android.douyin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure HTTPS/protobuf client for Douyin Web IM.
 * Ported directly from backend/douyin/im_client.py.
 *
 * Safety bottom line preserved for open-source personal use:
 * - Only existing joined private/group conversations with verified live streaks
 *   (or inside platform recovery window) may receive messages.
 * - Custom user message text is allowed (1..200 chars).
 */
class DouyinImClient(
    private var session: DouyinSession,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val onSessionUpdated: ((DouyinSession) -> Unit)? = null,
) {
    private val sequence = AtomicInteger(10_000 + random.nextInt(1_000_000))

    fun currentSession(): DouyinSession = session

    fun replaceSession(updated: DouyinSession) {
        if (session.uid.isNotBlank() && updated.uid.isNotBlank() && updated.uid != session.uid) {
            throw NotLoggedInException("账号身份不匹配，请重新登录")
        }
        session = updated
    }

    private fun envelope(cmd: Int, body: List<WireProtobuf.Field>, inboxType: Int = 0): Pair<Int, ByteArray> {
        val seq = sequence.incrementAndGet()
        val ua = session.userAgent
        val proto = session.protocol
        val headers = LinkedHashMap<String, String>().apply {
            put("session_aid", "6383")
            put("session_did", "0")
            put("app_name", "douyin_pc")
            put("priority_region", "cn")
            put("user_agent", ua)
            put("cookie_enabled", "true")
            put("browser_language", "zh-CN")
            put("browser_platform", "Win32")
            put("browser_name", "Mozilla")
            put("browser_version", ua.removePrefix("Mozilla/"))
            put("browser_online", "true")
            put("screen_width", "1366")
            put("screen_height", "850")
            put("timezone_name", "Asia/Shanghai")
            put("deviceId", "0")
            put("is-retry", "0")
            if (cmd == 100) {
                if (proto.identitySecurityToken.isNotBlank()) {
                    put("identity_security_token", proto.identitySecurityToken)
                }
                if (proto.identitySecurityDeviceId.isNotBlank()) {
                    put("identity_security_device_id", proto.identitySecurityDeviceId)
                }
                if (proto.identitySecurityAid.isNotBlank()) {
                    put("identity_security_aid", proto.identitySecurityAid)
                }
            }
        }

        val fields = mutableListOf(
            WireProtobuf.integer(1, cmd),
            WireProtobuf.integer(2, seq),
            WireProtobuf.blob(3, proto.sdkVersion.ifBlank { "0.1.8" }),
            WireProtobuf.integer(5, 3),
            WireProtobuf.integer(6, inboxType),
            WireProtobuf.blob(7, proto.buildNumber.ifBlank { "0d50935:feat/pc-im-groupB" }),
            WireProtobuf.blob(8, listOf(WireProtobuf.blob(cmd, body))),
            WireProtobuf.blob(9, "0"),
            WireProtobuf.blob(11, "douyin_pc"),
            WireProtobuf.blob(14, "360000"),
            WireProtobuf.integer(18, if (cmd == 100) proto.authType else 1),
            WireProtobuf.blob(21, "douyin_web"),
            WireProtobuf.blob(22, "web_sdk"),
        )
        for ((k, v) in headers) {
            fields.add(WireProtobuf.blob(15, listOf(WireProtobuf.blob(1, k), WireProtobuf.blob(2, v))))
        }
        return seq to WireProtobuf.encode(fields)
    }

    private suspend fun post(
        cmd: Int,
        path: String,
        body: List<WireProtobuf.Field>,
        inboxType: Int = 0,
    ): List<WireProtobuf.Field> = withContext(Dispatchers.IO) {
        val (seq, raw) = envelope(cmd, body, inboxType)
        val reqBuilder = Request.Builder()
            .url(DOUYIN_IM_ORIGIN + path)
            .header("User-Agent", session.userAgent)
            .header("Referer", "$DOUYIN_ORIGIN/")
            .header("Origin", DOUYIN_ORIGIN)
            .header("Cookie", session.cookieHeaderValue())
            .header("Accept", "application/x-protobuf")
            .post(raw.toRequestBody(PROTOBUF_MEDIA_TYPE))

        if (cmd == 100) {
            val signedHeaders = TicketSigner.ticketHeaders(session, path)
            for ((k, v) in signedHeaders) {
                reqBuilder.header(k, v)
            }
        }

        val responseFields: List<WireProtobuf.Field> = try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val data = resp.body?.bytes() ?: ByteArray(0)
                if (data.size > WireProtobuf.MAX_BYTES) {
                    throw ImApiException("IM 响应过大，已中止", halt = true, uncertain = cmd == 100)
                }
                if (resp.code == 401 || resp.code == 403) {
                    throw NotLoggedInException("登录凭据已失效，请重新登录抖音")
                }
                if (resp.code == 429) {
                    throw ImApiException("触发平台限流，请稍后再试", halt = true, retryable = true, failureCode = "rate_limited")
                }
                if (resp.code != 200) {
                    throw ImApiException(
                        "IM 服务返回 HTTP ${resp.code}",
                        retryable = cmd != 100,
                        uncertain = cmd == 100 && resp.code >= 500,
                        failureCode = "http_${resp.code}",
                    )
                }
                val trimmedStart = data.firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() && it != '\t'.code.toByte() }
                if (trimmedStart == '{'.code.toByte()) {
                    throw ImApiException(
                        "抖音要求重新验证登录凭据，请打开登录页完成验证",
                        halt = true,
                        uncertain = cmd == 100,
                        failureCode = "verification_required",
                    )
                }
                val contentType = resp.header("Content-Type").orEmpty()
                if (!contentType.contains("protobuf", ignoreCase = true) || data.isEmpty()) {
                    throw ImApiException("接口未返回有效协议回执，请检查登录状态", halt = true, uncertain = cmd == 100)
                }
                WireProtobuf.decode(data)
            }
        } catch (e: NotLoggedInException) {
            throw e
        } catch (e: ImApiException) {
            throw e
        } catch (e: IOException) {
            val beforeWrite = e is ConnectException || e is UnknownHostException ||
                (e is SocketTimeoutException && e.message?.contains("connect", ignoreCase = true) == true)
            val uncertain = cmd == 100 && !beforeWrite
            val detail = if (cmd == 100) "网络异常，已停止发送，请核对会话记录" else "网络异常，请检查手机网络连接"
            throw ImApiException(
                detail,
                halt = true,
                retryable = !uncertain,
                uncertain = uncertain,
                failureCode = if (uncertain) "network_uncertain" else "network_before_send",
            )
        } catch (_: Exception) {
            throw ImApiException("接口协议响应无法识别", halt = true, uncertain = cmd == 100)
        }

        if (WireProtobuf.firstLong(responseFields, 1)?.toInt() != cmd ||
            WireProtobuf.firstLong(responseFields, 2)?.toInt() != seq
        ) {
            throw ImApiException("接口回执与本次请求不匹配", halt = true, uncertain = cmd == 100)
        }

        val responseUid = WireProtobuf.firstLong(responseFields, 13)
        if (responseUid != null && session.uid.isNotBlank() && responseUid.toString() != session.uid) {
            throw ImApiException("接口返回的账号身份不匹配", halt = true, uncertain = cmd == 100, failureCode = "identity_mismatch")
        }

        val status = WireProtobuf.firstLong(responseFields, 3, 0L) ?: 0L
        val message = WireProtobuf.text(responseFields, 4)
        if (status != 0L || message != "OK") {
            val code = if (SAFE_ERROR_REGEX.matches(message)) message else "REJECTED"
            throw ImApiException(
                "接口拒绝请求（$code，业务码 $status）",
                halt = true,
                failureCode = "im_$status",
            )
        }

        val payload = WireProtobuf.nested(WireProtobuf.nested(responseFields, 6), cmd)
        if (payload.isEmpty()) {
            throw ImApiException("接口未返回业务回执", halt = true, uncertain = cmd == 100)
        }

        if (session.uid.isBlank() && responseUid != null && responseUid > 0L) {
            session = session.copy(uid = responseUid.toString())
            onSessionUpdated?.invoke(session)
        }
        payload
    }

    suspend fun health(): String {
        post(
            cmd = 203,
            path = INIT_PATH,
            body = listOf(
                WireProtobuf.integer(1, 0),
                WireProtobuf.integer(4, 1),
                WireProtobuf.integer(5, 1),
            ),
        )
        if (session.uid.isBlank() || !session.uid.all { it.isDigit() }) {
            throw NotLoggedInException("接口未能确认有效的抖音账号身份，请重新登录")
        }
        return session.uid
    }

    suspend fun conversations(): List<DouyinConversation> {
        if (session.uid.isBlank()) {
            health()
        }
        var version: Long? = null
        val seenSignatures = HashSet<String>()
        val found = LinkedHashMap<String, DouyinConversation>()

        for (page in 0 until MAX_PAGES) {
            val request = mutableListOf(
                WireProtobuf.integer(2, page),
                WireProtobuf.integer(3, 50),
                WireProtobuf.integer(4, 1),
            )
            if (version != null) {
                request.add(WireProtobuf.integer(1, version))
            }
            val body = post(2043, CONVERSATIONS_PATH, request)
            val pageIds = ArrayList<String>()
            for (f in body) {
                if (f.number == 1 && f.wire == 2) {
                    val raw = WireProtobuf.firstBytes(WireProtobuf.decode(f.bytesValue), 1)
                        ?: throw ImApiException("会话分页内容不完整，已保留本地数据")
                    val conv = parseConversation(raw, session.uid)
                    if (conv != null) {
                        found[conv.uid] = conv
                        pageIds.add(conv.uid)
                    }
                }
            }
            val more = WireProtobuf.firstLong(body, 2)
            val nextVersion = WireProtobuf.firstLong(body, 3)
            if (more == null || (more != 0L && more != 1L) || nextVersion == null || nextVersion < 0L) {
                throw ImApiException("会话分页游标异常，已保留本地数据")
            }
            if (more == 0L) {
                return found.values.toList()
            }
            val sig = pageIds.sorted().joinToString(",")
            if (nextVersion == 0L || (sig.isNotEmpty() && !seenSignatures.add(sig))) {
                throw ImApiException("会话分页游标异常，已保留本地数据")
            }
            version = nextVersion
            delay(150L)
        }
        throw ImApiException("会话分页超过上限，已保留本地数据")
    }

    suspend fun profileName(conv: DouyinConversation): String = withContext(Dispatchers.IO) {
        if (conv.isGroup) {
            return@withContext conv.name.ifBlank { "未命名群聊" }
        }
        val url = PROFILE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("user_id", conv.uid)
            .addQueryParameter("device_platform", "webapp")
            .addQueryParameter("aid", "6383")
            .addQueryParameter("channel", "channel_pc_web")
            .addQueryParameter("source", "channel_pc_web")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", session.userAgent)
            .header("Referer", "$DOUYIN_ORIGIN/")
            .header("Origin", DOUYIN_ORIGIN)
            .header("Cookie", session.cookieHeaderValue())
            .get()
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code != 200) return@withContext ""
                val text = resp.body?.string().orEmpty()
                val obj = JSONObject(text)
                if (obj.optInt("status_code", -1) != 0) return@withContext ""
                val user = obj.optJSONObject("user") ?: return@withContext ""
                if (user.optString("uid") != conv.uid) return@withContext ""
                user.optString("nickname", "").trim()
            }
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun conversationInfo(targets: List<DouyinConversation>): List<DouyinConversation> {
        val found = ArrayList<DouyinConversation>()
        val byInbox = targets.groupBy { it.inboxType }
        for ((inbox, items) in byInbox) {
            for (batch in items.chunked(50)) {
                val body = ArrayList<WireProtobuf.Field>(batch.size)
                val expected = HashMap<String, Pair<String, Int>>(batch.size)
                for (t in batch) {
                    val sid = t.conversationShortId.toLongOrNull()
                    if (t.conversationId.isBlank() || sid == null || sid <= 0L || t.conversationType !in 1..2) {
                        throw ImApiException("会话身份不完整，请先重新同步好友", halt = true)
                    }
                    expected[t.conversationId] = t.conversationShortId to t.conversationType
                    body.add(
                        WireProtobuf.blob(
                            1,
                            listOf(
                                WireProtobuf.blob(1, t.conversationId),
                                WireProtobuf.integer(2, sid),
                                WireProtobuf.integer(3, t.conversationType),
                            ),
                        ),
                    )
                }
                val result = post(610, INFO_PATH, body, inboxType = inbox)
                val seen = HashSet<String>()
                for (field in result) {
                    if (field.number != 1 || field.wire != 2) continue
                    val conv = parseConversation(field.bytesValue, session.uid) ?: continue
                    val exp = expected[conv.conversationId]
                    if (exp == null || !seen.add(conv.conversationId) ||
                        exp.first != conv.conversationShortId ||
                        exp.second != conv.conversationType ||
                        conv.inboxType != inbox
                    ) {
                        throw ImApiException("会话回执身份不匹配，已停止发送", halt = true)
                    }
                    found.add(conv)
                }
            }
        }
        return found
    }

    suspend fun findSentMessage(
        conv: DouyinConversation,
        clientMessageId: String,
        expectedText: String,
    ): String {
        val sid = conv.conversationShortId.toLongOrNull() ?: return ""
        var cursor = 0L
        for (page in 0 until 2) {
            val payload = post(
                cmd = 301,
                path = HISTORY_PATH,
                body = listOf(
                    WireProtobuf.blob(1, conv.conversationId),
                    WireProtobuf.integer(2, conv.conversationType),
                    WireProtobuf.integer(3, sid),
                    WireProtobuf.integer(4, if (page == 0) 3 else 1),
                    WireProtobuf.integer(5, cursor),
                    WireProtobuf.integer(6, 50),
                ),
                inboxType = conv.inboxType,
            )
            for (field in payload) {
                if (field.number != 1 || field.wire != 2) continue
                val msg = WireProtobuf.decode(field.bytesValue)
                if (WireProtobuf.text(msg, 1) != conv.conversationId ||
                    WireProtobuf.firstLong(msg, 2)?.toInt() != conv.conversationType ||
                    WireProtobuf.firstLong(msg, 5)?.toString() != conv.conversationShortId ||
                    WireProtobuf.firstLong(msg, 7)?.toString() != session.uid ||
                    WireProtobuf.mapEntries(msg, 9)["s:client_message_id"] != clientMessageId
                ) {
                    continue
                }
                val serverId = WireProtobuf.firstLong(msg, 3, 0L) ?: 0L
                val textBody = try {
                    JSONObject(WireProtobuf.text(msg, 8)).optString("text", "")
                } catch (_: Exception) {
                    ""
                }
                if (serverId > 0L && textBody == expectedText) {
                    return serverId.toString()
                }
            }
            val nextCursor = WireProtobuf.firstLong(payload, 2, 0L) ?: 0L
            val hasMore = (WireProtobuf.firstLong(payload, 3, 0L) ?: 0L) != 0L
            if (!hasMore || nextCursor <= 0L || nextCursor == cursor) break
            cursor = nextCursor
        }
        return ""
    }

    suspend fun sendText(
        conv: DouyinConversation,
        displayName: String,
        message: String,
        clientMessageId: String,
        expectedRunDateBeijing: String? = null,
    ): SendOutcome {
        val startedMs = System.currentTimeMillis()
        val trimmed = message.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_CUSTOM_MESSAGE_LENGTH) {
            return SendOutcome(
                targetName = displayName,
                ok = false,
                detail = "发送文案需为 1 至 $MAX_CUSTOM_MESSAGE_LENGTH 个字符",
                message = message,
                halt = true,
            )
        }
        session.requireSendKeys()

        val sid = conv.conversationShortId.toLongOrNull()
        val privateMatch = PRIVATE_CID_REGEX.matchEntire(conv.conversationId)
        val identityOk = when (conv.conversationType) {
            1 -> privateMatch != null && setOf(privateMatch.groupValues[1], privateMatch.groupValues[2]) == setOf(session.uid, conv.uid)
            2 -> conv.uid == "group:${conv.conversationShortId}" && conv.conversationId.isNotBlank() && conv.conversationId.length <= 150
            else -> false
        }
        if (!identityOk || sid == null || sid <= 0L || conv.ticket.isBlank()) {
            return SendOutcome(
                targetName = displayName,
                ok = false,
                detail = "会话信息不完整，请先重新同步好友与群聊",
                message = trimmed,
                halt = true,
            )
        }

        val contentJson = JSONObject().apply {
            put("mention_users", JSONArray())
            put("aweType", 700)
            put("richTextInfos", JSONArray())
            put("text", trimmed)
        }.toString()

        return try {
            // Live verification before every send: enforces the streak/recovery safety bottom line.
            val refreshed = conversationInfo(listOf(conv))
            val current = refreshed.firstOrNull()
            val nowSec = System.currentTimeMillis() / 1000L
            if (current == null || current.uid != conv.uid || !current.streakActive || current.streakValidUntilSec <= nowSec) {
                return SendOutcome(
                    targetName = displayName,
                    ok = false,
                    detail = STREAK_REQUIRED_MESSAGE,
                    latencyMs = System.currentTimeMillis() - startedMs,
                    message = trimmed,
                    clientMessageId = clientMessageId,
                    halt = false,
                    failureCode = "no_live_streak",
                )
            }
            if (expectedRunDateBeijing != null) {
                val todayBeijing = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString()
                if (expectedRunDateBeijing != todayBeijing) {
                    return SendOutcome(
                        targetName = displayName,
                        ok = false,
                        detail = "已跨北京时间日期，本次任务已停止",
                        latencyMs = System.currentTimeMillis() - startedMs,
                        message = trimmed,
                        halt = true,
                    )
                }
            }

            val stime = "${System.currentTimeMillis()}.${"%05d".format(random.nextInt(100_000))}"
            val extPairs = linkedMapOf(
                "s:mentioned_users" to "",
                "s:client_message_id" to clientMessageId,
                "s:stime" to stime,
            )
            val body = mutableListOf(
                WireProtobuf.blob(1, conv.conversationId),
                WireProtobuf.integer(2, conv.conversationType),
                WireProtobuf.integer(3, sid),
                WireProtobuf.blob(4, contentJson),
            )
            for ((k, v) in extPairs) {
                body.add(WireProtobuf.blob(5, listOf(WireProtobuf.blob(1, k), WireProtobuf.blob(2, v))))
            }
            body.add(WireProtobuf.integer(6, 7))
            body.add(WireProtobuf.blob(7, current.ticket))
            body.add(WireProtobuf.blob(8, clientMessageId))

            val result = post(100, SEND_PATH, body, inboxType = current.inboxType)
            val serverId = WireProtobuf.firstLong(result, 1, 0L) ?: 0L
            val status = WireProtobuf.firstLong(result, 3, -1L)
            val checkCode = WireProtobuf.firstLong(result, 5, -1L)
            val echoed = WireProtobuf.text(result, 4)

            val ok = serverId > 0L && status == 0L && checkCode == 0L &&
                (echoed.isEmpty() || echoed == clientMessageId)
            val rejected = !ok && serverId == 0L && status != null && checkCode != null &&
                (status != 0L || checkCode != 0L)

            val detail = when {
                ok -> "发送成功"
                rejected -> "平台拒绝发送（状态 $status，校验码 $checkCode）"
                else -> "未收到明确回执，等待核对"
            }
            SendOutcome(
                targetName = displayName,
                ok = ok,
                detail = detail,
                latencyMs = System.currentTimeMillis() - startedMs,
                message = trimmed,
                clientMessageId = clientMessageId,
                serverMessageId = if (ok) serverId.toString() else "",
                uncertain = !ok && !rejected,
                halt = !ok,
                failureCode = when {
                    ok -> ""
                    rejected -> "send_rejected_${status}_${checkCode}"
                    else -> "send_unknown"
                },
            )
        } catch (e: ImApiException) {
            SendOutcome(
                targetName = displayName,
                ok = false,
                detail = e.message ?: "发送失败",
                latencyMs = System.currentTimeMillis() - startedMs,
                message = trimmed,
                clientMessageId = clientMessageId,
                uncertain = e.uncertain,
                halt = true,
                retryable = e.retryable,
                failureCode = e.failureCode.ifBlank { if (e.uncertain) "send_unknown" else "pre_send_failed" },
            )
        }
    }

    companion object {
        const val INIT_PATH = "/v2/message/get_by_user_init"
        const val CONVERSATIONS_PATH = "/v1/message/get_message_by_init"
        const val SEND_PATH = "/v1/message/send"
        const val INFO_PATH = "/v2/conversation/get_info_list"
        const val HISTORY_PATH = "/v1/message/get_by_conversation"
        const val PROFILE_URL = "https://www.douyin.com/aweme/v1/web/user/profile/other/"
        private const val MAX_PAGES = 200
        private const val MAX_REASONABLE_EPOCH_SEC = 253_402_300_800L

        private val PROTOBUF_MEDIA_TYPE = "application/x-protobuf".toMediaType()
        private val PRIVATE_CID_REGEX = Regex("""0:1:(\d+):(\d+)""")
        private val SAFE_ERROR_REGEX = Regex("""[A-Z_]{1,48}""")
        private val random = SecureRandom()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()

        /**
         * Parse streak window from conversation ext map.
         * Allows live LIGHT(1)/GRAY(2) streaks and platform RECOVER(3) window.
         */
        fun parseStreakInfo(ext: Map<String, String>, nowSec: Long = System.currentTimeMillis() / 1000L): StreakInfo {
            val raw = ext["a:consecutive_chat_data"] ?: return StreakInfo(0, false, 0L, 0)
            return try {
                val obj = JSONObject(raw)
                val windows = obj.optJSONArray("flame_infos") ?: return StreakInfo(0, false, 0L, 0)
                if (windows.length() > 100) return StreakInfo(0, false, 0L, 0)
                for (i in 0 until windows.length()) {
                    val w = windows.optJSONObject(i) ?: return StreakInfo(0, false, 0L, 0)
                    if (!w.has("start") || !w.has("end") || !w.has("days") || !w.has("state")) continue
                    val start = w.optLong("start", -1L)
                    val end = w.optLong("end", -1L)
                    val days = w.optInt("days", -1)
                    val state = w.optInt("state", -1)
                    if (start in 0..nowSec && nowSec < end && end < MAX_REASONABLE_EPOCH_SEC && days in 0..1_000_000) {
                        return if (state in 1..3 && days > 0) {
                            StreakInfo(days = days, active = true, validUntilSec = end, state = state)
                        } else {
                            StreakInfo(days = maxOf(days, 0), active = false, validUntilSec = 0L, state = state)
                        }
                    }
                }
                StreakInfo(0, false, 0L, 0)
            } catch (_: Exception) {
                StreakInfo(0, false, 0L, 0)
            }
        }

        fun parseConversation(
            data: ByteArray,
            ownUid: String,
            nowSec: Long = System.currentTimeMillis() / 1000L,
        ): DouyinConversation? {
            val c = WireProtobuf.decode(data)
            val kind = WireProtobuf.firstLong(c, 3)?.toInt() ?: return null
            val isMember = WireProtobuf.firstLong(c, 8, 0L) ?: 0L
            if (kind !in 1..2 || isMember != 1L) return null

            val cid = WireProtobuf.text(c, 1)
            val sid = WireProtobuf.firstLong(c, 2) ?: return null
            val ticket = WireProtobuf.text(c, 4)
            if (cid.isBlank() || cid.length > 150 || sid <= 0L || ticket.isBlank()) return null

            val uid = if (kind == 1) {
                val match = PRIVATE_CID_REGEX.matchEntire(cid) ?: return null
                val g1 = match.groupValues[1]
                val g2 = match.groupValues[2]
                if (ownUid != g1 && ownUid != g2) return null
                val peers = setOf(g1, g2) - ownUid
                if (peers.size != 1) return null
                peers.first()
            } else {
                "group:$sid"
            }

            val participants = WireProtobuf.nested(c, 6)
            var secUid = ""
            for (f in participants) {
                if (f.number == 1 && f.wire == 2) {
                    val p = WireProtobuf.decode(f.bytesValue)
                    if (WireProtobuf.firstLong(p, 1)?.toString() == uid) {
                        secUid = WireProtobuf.text(p, 5)
                    }
                }
            }

            val inbox = WireProtobuf.firstLong(c, 9, 0L) ?: 0L
            if (inbox !in 0L..Int.MAX_VALUE.toLong()) return null

            val core = WireProtobuf.nested(c, 50)
            val ext = WireProtobuf.mapEntries(core, 11)
            var streak = parseStreakInfo(ext, nowSec)
            val setting = WireProtobuf.mapEntries(WireProtobuf.nested(c, 51), 9)
            if (setting["a:consecutive_conv_switch_off"] == "1" || ext["a:s_banned"] == "1") {
                streak = streak.copy(active = false, validUntilSec = 0L)
            }
            val groupName = if (kind == 2) WireProtobuf.text(core, 5) else ""
            return DouyinConversation(
                uid = uid,
                conversationId = cid,
                conversationShortId = sid.toString(),
                ticket = ticket,
                name = groupName,
                streakDays = streak.days,
                secUid = secUid,
                conversationType = kind,
                streakActive = streak.active,
                streakValidUntilSec = streak.validUntilSec,
                inboxType = inbox.toInt(),
                streakState = streak.state,
            )
        }
    }
}
