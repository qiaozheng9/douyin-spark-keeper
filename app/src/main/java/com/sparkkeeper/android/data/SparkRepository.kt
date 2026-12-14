package com.sparkkeeper.android.data

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.sparkkeeper.android.douyin.DouyinImClient
import com.sparkkeeper.android.douyin.DouyinSession
import com.sparkkeeper.android.douyin.IdentityTokenRefresher
import com.sparkkeeper.android.douyin.ImApiException
import com.sparkkeeper.android.douyin.NotLoggedInException
import com.sparkkeeper.android.douyin.STREAK_REQUIRED_MESSAGE
import com.sparkkeeper.android.scheduler.SparkScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom
import java.time.LocalDate
import java.util.UUID

data class RunResultSummary(
    val sent: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val uncertain: Int = 0,
    val haltedReason: String = "",
    val needsRelogin: Boolean = false,
) {
    fun toDisplayString(): String = buildString {
        append("成功 $sent")
        if (skipped > 0) append("，今日已发跳过 $skipped")
        if (failed > 0) append("，失败 $failed")
        if (uncertain > 0) append("，待核对 $uncertain")
        if (haltedReason.isNotBlank()) append("（$haltedReason）")
    }
}

class SparkRepository(
    private val context: Context,
) {
    private val db = SparkDatabase.getInstance(context)
    private val conversationDao = db.conversationDao()
    private val quotaDao = db.dailyQuotaDao()
    private val logDao = db.sendLogDao()
    private val secretStore = LocalSecretStore(context)
    val settingsStore = SettingsStore(context)
    private val identityRefresher = IdentityTokenRefresher(context)

    private val runMutex = Mutex()
    private val random = SecureRandom()

    private val _sessionFlow = MutableStateFlow<DouyinSession?>(null)
    val sessionFlow: StateFlow<DouyinSession?> = _sessionFlow.asStateFlow()

    private val _isRunningFlow = MutableStateFlow(false)
    val isRunningFlow: StateFlow<Boolean> = _isRunningFlow.asStateFlow()

    private val _progressTextFlow = MutableStateFlow("")
    val progressTextFlow: StateFlow<String> = _progressTextFlow.asStateFlow()

    val settingsFlow: Flow<SparkSettings> = settingsStore.settingsFlow
    val logsFlow: Flow<List<SendLogEntity>> = logDao.observeRecent()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val conversationsFlow: Flow<List<ConversationEntity>> = _sessionFlow.flatMapLatest { session ->
        val uid = session?.uid.orEmpty()
        if (uid.isBlank()) flowOf(emptyList()) else conversationDao.observeByAccount(uid)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val todaySentUidsFlow: Flow<List<String>> = _sessionFlow.flatMapLatest { session ->
        val uid = session?.uid.orEmpty()
        if (uid.isBlank()) flowOf(emptyList())
        else quotaDao.observeSentFriendUids(uid, SparkScheduler.todayBeijing())
    }

    suspend fun initialize() {
        val saved = secretStore.loadSession()
        _sessionFlow.value = saved
        val settings = settingsStore.current()
        if (settings.scheduleEnabled && saved != null) {
            SparkScheduler.scheduleNext(
                context = context,
                enabled = true,
                startHour = settings.sendStartHour,
                minute = settings.sendMinute,
                lastScheduledRunDate = settings.lastScheduledRunDate,
            )
        }
        // Keep quota table tidy (retain last 30 days)
        val cutoff = LocalDate.now(SparkScheduler.BEIJING_ZONE).minusDays(30).toString()
        quotaDao.pruneOlderThan(cutoff)
    }

    /**
     * Validate a newly captured WebView login session (health check + identity_security_token)
     * before encrypting and saving it locally.
     */
    suspend fun verifyAndSaveLogin(rawSession: DouyinSession): DouyinSession {
        rawSession.requireSendKeys()
        var session = rawSession
        val client = DouyinImClient(session)
        val verifiedUid = client.health()
        session = client.currentSession().copy(uid = verifiedUid)

        // Immediately initialize server_cert & identity_security_token so sending is ready right away
        session = identityRefresher.refreshIdentity(session)

        // If user switched to a different Douyin account, clear previous account's friend cache
        val prevUid = _sessionFlow.value?.uid.orEmpty()
        if (prevUid.isNotBlank() && prevUid != session.uid) {
            conversationDao.clearByAccount(prevUid)
        }

        secretStore.saveSession(session)
        _sessionFlow.value = session
        return session
    }

    suspend fun logout() {
        val currentUid = _sessionFlow.value?.uid.orEmpty()
        secretStore.clearSession()
        _sessionFlow.value = null
        if (currentUid.isNotBlank()) {
            conversationDao.clearByAccount(currentUid)
        }
        SparkScheduler.cancel(context)
        val currentSettings = settingsStore.current()
        if (currentSettings.scheduleEnabled) {
            settingsStore.updateSchedule(false, currentSettings.sendStartHour, currentSettings.sendMinute)
        }
        withContext(Dispatchers.Main) {
            try {
                val cm = CookieManager.getInstance()
                cm.removeAllCookies(null)
                cm.flush()
                WebStorage.getInstance().deleteAllData()
            } catch (_: Exception) {
            }
        }
    }

    suspend fun syncConversations(onStatus: ((String) -> Unit)? = null): Int {
        val session = _sessionFlow.value ?: secretStore.loadSession()
            ?: throw NotLoggedInException("请先登录抖音账号")
        session.requireSendKeys()
        val client = DouyinImClient(session) { updated ->
            _sessionFlow.value = updated
        }
        onStatus?.invoke("正在拉取好友与群聊列表…")
        val remote = client.conversations()
        val finalSession = client.currentSession()
        if (finalSession != session) {
            secretStore.saveSession(finalSession)
            _sessionFlow.value = finalSession
        }

        val existingMap = conversationDao.getAllByAccount(finalSession.uid).associateBy { it.uid }
        val nowMillis = System.currentTimeMillis()
        val entities = ArrayList<ConversationEntity>(remote.size)

        // Fetch profile nicknames for 1-to-1 chats that have streaks or lack a cached name
        var fetchedNames = 0
        for ((index, conv) in remote.withIndex()) {
            val prev = existingMap[conv.uid]
            var name = when {
                conv.isGroup -> conv.name.ifBlank { prev?.nickname.orEmpty().ifBlank { "未命名群聊" } }
                conv.name.isNotBlank() -> conv.name
                !prev?.nickname.isNullOrBlank() && prev?.nickname != conv.uid -> prev!!.nickname
                else -> ""
            }
            if (!conv.isGroup && name.isBlank() && (conv.streakActive || fetchedNames < 40)) {
                if (fetchedNames % 5 == 0) {
                    onStatus?.invoke("正在补全好友昵称 (${index + 1}/${remote.size})…")
                }
                name = client.profileName(conv)
                fetchedNames++
                if (fetchedNames % 4 == 0) delay(120L)
            }
            if (name.isBlank()) {
                name = prev?.nickname.orEmpty().ifBlank { if (conv.isGroup) "未命名群聊" else conv.uid }
            }

            // Safety rule: automatically unselect conversations whose streak & recovery window expired
            val keepSelected = (prev?.selected == true) && conv.streakActive

            entities.add(
                ConversationEntity(
                    uid = conv.uid,
                    accountUid = finalSession.uid,
                    nickname = name,
                    alias = prev?.alias.orEmpty(),
                    selected = keepSelected,
                    streakDays = conv.streakDays,
                    streakActive = conv.streakActive,
                    streakState = conv.streakState,
                    streakValidUntilSec = conv.streakValidUntilSec,
                    conversationType = conv.conversationType,
                    inboxType = conv.inboxType,
                    conversationId = conv.conversationId,
                    conversationShortId = conv.conversationShortId,
                    ticket = conv.ticket,
                    updatedAtMillis = nowMillis,
                ),
            )
        }

        if (entities.isNotEmpty()) {
            conversationDao.upsertAll(entities)
            conversationDao.deleteRemoved(finalSession.uid, entities.map { it.uid })
        } else {
            conversationDao.clearByAccount(finalSession.uid)
        }
        settingsStore.recordSync(nowMillis)
        return entities.size
    }

    suspend fun toggleConversationSelected(uid: String, selected: Boolean): Result<Unit> {
        val item = conversationDao.getByUid(uid) ?: return Result.failure(IllegalArgumentException("未找到该会话"))
        if (selected && !item.streakActive) {
            return Result.failure(IllegalStateException(STREAK_REQUIRED_MESSAGE))
        }
        conversationDao.updateSelected(uid, selected)
        return Result.success(Unit)
    }

    suspend fun selectAllActiveStreaks(selected: Boolean) {
        val uid = _sessionFlow.value?.uid ?: return
        val all = conversationDao.getAllByAccount(uid)
        val updated = all.map { entity ->
            if (selected) {
                entity.copy(selected = entity.streakActive)
            } else {
                entity.copy(selected = false)
            }
        }
        conversationDao.upsertAll(updated)
    }

    suspend fun updateAlias(uid: String, alias: String) {
        conversationDao.updateAlias(uid, alias.trim().take(50))
    }

    suspend fun saveSchedule(enabled: Boolean, startHour: Int, minute: Int): Long? {
        settingsStore.updateSchedule(enabled, startHour, minute)
        val settings = settingsStore.current()
        return SparkScheduler.scheduleNext(
            context = context,
            enabled = enabled,
            startHour = settings.sendStartHour,
            minute = settings.sendMinute,
            lastScheduledRunDate = settings.lastScheduledRunDate,
        )
    }

    suspend fun saveMessages(messages: List<String>, randomMode: Boolean) {
        settingsStore.updateMessages(messages, randomMode)
    }

    suspend fun clearLogs() {
        logDao.clearLogs()
    }

    suspend fun executeSparkRun(
        trigger: String,
        onProgress: ((String) -> Unit)? = null,
    ): RunResultSummary {
        if (!runMutex.tryLock()) {
            return RunResultSummary(haltedReason = "已有发送任务正在进行中")
        }
        _isRunningFlow.value = true
        try {
            val today = SparkScheduler.todayBeijing()
            val initialSession = _sessionFlow.value ?: secretStore.loadSession()
            if (initialSession == null || !initialSession.hasSessionCookie || !initialSession.hasSendKeys) {
                val summary = RunResultSummary(haltedReason = "未登录或凭据不完整，请重新登录抖音", needsRelogin = true)
                settingsStore.recordRun(summary.toDisplayString())
                return summary
            }
            var session: DouyinSession = initialSession

            val settings = settingsStore.current()
            val selected = conversationDao.getSelectedByAccount(session.uid)
            if (selected.isEmpty()) {
                val summary = RunResultSummary(haltedReason = "尚未勾选任何有火花的好友或群聊")
                settingsStore.recordRun(summary.toDisplayString(), if (trigger == "scheduled") today else null)
                return summary
            }

            // Refresh short-lived identity_security_token if older than 14 minutes
            if (session.protocol.needsIdentityRefresh()) {
                val msg = "正在刷新私信身份令牌…"
                _progressTextFlow.value = msg
                onProgress?.invoke(msg)
                try {
                    session = identityRefresher.refreshIdentity(session)
                    secretStore.saveSession(session)
                    _sessionFlow.value = session
                } catch (e: NotLoggedInException) {
                    val summary = RunResultSummary(haltedReason = e.message ?: "登录已失效", needsRelogin = true)
                    settingsStore.recordRun(summary.toDisplayString())
                    return summary
                } catch (e: ImApiException) {
                    val summary = RunResultSummary(
                        haltedReason = e.message ?: "身份令牌刷新失败",
                        needsRelogin = e.failureCode == "verification_required" || e.failureCode.startsWith("passport_"),
                    )
                    settingsStore.recordRun(summary.toDisplayString())
                    return summary
                }
            }

            val client = DouyinImClient(session)
            var sent = 0
            var skipped = 0
            var failed = 0
            var uncertain = 0
            var haltedReason = ""
            var needsRelogin = false
            var attemptedAny = false

            for ((index, target) in selected.withIndex()) {
                val displayName = target.displayName
                val stepMsg = "正在处理 (${index + 1}/${selected.size})：$displayName"
                _progressTextFlow.value = stepMsg
                onProgress?.invoke(stepMsg)

                // Safety bottom line #1: Hard per-day quota (1 message per friend per Beijing day)
                val reservedId = quotaDao.reserve(
                    DailyQuotaEntity(
                        accountUid = session.uid,
                        friendUid = target.uid,
                        runDate = today,
                        reservedAtMillis = System.currentTimeMillis(),
                    ),
                )
                if (reservedId == -1L) {
                    skipped++
                    logDao.insert(
                        SendLogEntity(
                            runDate = today,
                            trigger = trigger,
                            friendUid = target.uid,
                            friendName = displayName,
                            message = "",
                            status = "skipped",
                            detail = "今天已向该会话发送过，已跳过防止重复发送",
                            createdAtMillis = System.currentTimeMillis(),
                        ),
                    )
                    continue
                }

                // Wait a polite human-like gap between sends to avoid triggering rate limits
                if (attemptedAny) {
                    val gapMs = 12_000L + random.nextInt(10_000)
                    _progressTextFlow.value = "等待安全间隔后继续下一位…"
                    onProgress?.invoke("等待安全间隔 (${gapMs / 1000}s)…")
                    delay(gapMs)
                }
                attemptedAny = true

                // Re-check identity token freshness mid-run for long lists
                if (session.protocol.needsIdentityRefresh()) {
                    try {
                        session = identityRefresher.refreshIdentity(session)
                        secretStore.saveSession(session)
                        _sessionFlow.value = session
                        client.replaceSession(session)
                    } catch (e: Exception) {
                        haltedReason = e.message ?: "令牌刷新失败，已停止后续发送"
                        needsRelogin = e is NotLoggedInException
                        failed++
                        logDao.insert(
                            SendLogEntity(
                                runDate = today,
                                trigger = trigger,
                                friendUid = target.uid,
                                friendName = displayName,
                                message = "",
                                status = "failed",
                                detail = haltedReason,
                                createdAtMillis = System.currentTimeMillis(),
                            ),
                        )
                        break
                    }
                }

                val message = settings.pickMessage(index + random.nextInt(100))
                val clientMsgId = UUID.randomUUID().toString()
                val outcome = try {
                    client.sendText(
                        conv = target.toDouyinConversation(),
                        displayName = displayName,
                        message = message,
                        clientMessageId = clientMsgId,
                        expectedRunDateBeijing = today,
                    )
                } catch (e: NotLoggedInException) {
                    haltedReason = e.message ?: "抖音登录已失效，请重新登录"
                    needsRelogin = true
                    failed++
                    logDao.insert(
                        SendLogEntity(
                            runDate = today,
                            trigger = trigger,
                            friendUid = target.uid,
                            friendName = displayName,
                            message = message,
                            status = "failed",
                            detail = haltedReason,
                            createdAtMillis = System.currentTimeMillis(),
                        ),
                    )
                    break
                }

                if (outcome.ok) {
                    sent++
                    logDao.insert(
                        SendLogEntity(
                            runDate = today,
                            trigger = trigger,
                            friendUid = target.uid,
                            friendName = displayName,
                            message = outcome.message,
                            status = "sent",
                            detail = outcome.detail,
                            serverMessageId = outcome.serverMessageId,
                            createdAtMillis = System.currentTimeMillis(),
                        ),
                    )
                } else if (outcome.uncertain) {
                    // Verify via conversation history without blind resending
                    val verifiedId = try {
                        delay(1500L)
                        client.findSentMessage(target.toDouyinConversation(), clientMsgId, outcome.message)
                    } catch (_: Exception) {
                        ""
                    }
                    if (verifiedId.isNotBlank()) {
                        sent++
                        logDao.insert(
                            SendLogEntity(
                                runDate = today,
                                trigger = trigger,
                                friendUid = target.uid,
                                friendName = displayName,
                                message = outcome.message,
                                status = "sent",
                                detail = "已从会话历史核对确认发送成功",
                                serverMessageId = verifiedId,
                                createdAtMillis = System.currentTimeMillis(),
                            ),
                        )
                    } else {
                        uncertain++
                        haltedReason = outcome.detail
                        logDao.insert(
                            SendLogEntity(
                                runDate = today,
                                trigger = trigger,
                                friendUid = target.uid,
                                friendName = displayName,
                                message = outcome.message,
                                status = "uncertain",
                                detail = outcome.detail,
                                createdAtMillis = System.currentTimeMillis(),
                            ),
                        )
                        break
                    }
                } else {
                    failed++
                    if (outcome.failureCode == "no_live_streak") {
                        // Update local state so user sees streak ended
                        conversationDao.updateSelected(target.uid, false)
                    }
                    logDao.insert(
                        SendLogEntity(
                            runDate = today,
                            trigger = trigger,
                            friendUid = target.uid,
                            friendName = displayName,
                            message = outcome.message,
                            status = "failed",
                            detail = outcome.detail,
                            createdAtMillis = System.currentTimeMillis(),
                        ),
                    )
                    if (outcome.halt) {
                        haltedReason = outcome.detail
                        if (outcome.failureCode == "verification_required") {
                            needsRelogin = true
                        }
                        break
                    }
                }
            }

            val summary = RunResultSummary(
                sent = sent,
                skipped = skipped,
                failed = failed,
                uncertain = uncertain,
                haltedReason = haltedReason,
                needsRelogin = needsRelogin,
            )
            settingsStore.recordRun(
                summary = summary.toDisplayString(),
                scheduledDate = if (trigger == "scheduled") today else null,
            )
            return summary
        } finally {
            _progressTextFlow.value = ""
            _isRunningFlow.value = false
            runMutex.unlock()
        }
    }
}
