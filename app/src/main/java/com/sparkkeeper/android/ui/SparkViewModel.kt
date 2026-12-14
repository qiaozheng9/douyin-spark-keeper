package com.sparkkeeper.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.sparkkeeper.android.SparkKeeperApp
import com.sparkkeeper.android.data.ConversationEntity
import com.sparkkeeper.android.data.SendLogEntity
import com.sparkkeeper.android.data.SparkSettings
import com.sparkkeeper.android.douyin.DouyinSession
import com.sparkkeeper.android.scheduler.SparkScheduler
import com.sparkkeeper.android.scheduler.SparkSendService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SparkViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as SparkKeeperApp
    private val repo = app.repository

    val session: StateFlow<DouyinSession?> = repo.sessionFlow
    val isRunning: StateFlow<Boolean> = repo.isRunningFlow
    val progressText: StateFlow<String> = repo.progressTextFlow

    val settings: StateFlow<SparkSettings> = repo.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SparkSettings())

    val conversations: StateFlow<List<ConversationEntity>> = repo.conversationsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val todaySentUids: StateFlow<Set<String>> = repo.todaySentUidsFlow
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val logs: StateFlow<List<SendLogEntity>> = repo.logsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _syncHint = MutableStateFlow("")
    val syncHint: StateFlow<String> = _syncHint.asStateFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents = _toastEvents.asSharedFlow()

    fun completeWebViewLogin(
        rawSession: DouyinSession,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        viewModelScope.launch {
            try {
                val saved = repo.verifyAndSaveLogin(rawSession)
                val label = saved.nickname.ifBlank { saved.uid }
                _toastEvents.tryEmit("登录成功：$label")
                onSuccess()
                // Kick off initial conversation sync automatically after login
                syncConversations()
            } catch (e: Exception) {
                onFailure(e.message ?: "登录凭据校验失败，请重试")
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repo.logout()
            _toastEvents.tryEmit("已解绑抖音账号并清除本地凭据")
        }
    }

    fun syncConversations() {
        if (_isSyncing.value) return
        viewModelScope.launch {
            _isSyncing.value = true
            _syncHint.value = "正在连接抖音同步会话…"
            try {
                val count = repo.syncConversations { status ->
                    _syncHint.value = status
                }
                _toastEvents.tryEmit("同步完成，共获取 $count 个会话")
            } catch (e: Exception) {
                _toastEvents.tryEmit(e.message ?: "同步失败，请稍后重试")
            } finally {
                _isSyncing.value = false
                _syncHint.value = ""
            }
        }
    }

    fun toggleSelect(uid: String, selected: Boolean) {
        viewModelScope.launch {
            val result = repo.toggleConversationSelected(uid, selected)
            result.onFailure { err ->
                _toastEvents.tryEmit(err.message ?: "无法更改勾选状态")
            }
        }
    }

    fun selectAllActive(selected: Boolean) {
        viewModelScope.launch {
            repo.selectAllActiveStreaks(selected)
            _toastEvents.tryEmit(if (selected) "已全选有火花和恢复期会话" else "已清空所有勾选")
        }
    }

    fun updateAlias(uid: String, alias: String) {
        viewModelScope.launch {
            repo.updateAlias(uid, alias)
            _toastEvents.tryEmit("备注已保存")
        }
    }

    fun saveSchedule(enabled: Boolean, startHour: Int, minute: Int) {
        viewModelScope.launch {
            if (enabled && session.value == null) {
                _toastEvents.tryEmit("请先登录抖音账号再开启定时任务")
                return@launch
            }
            val nextMillis = repo.saveSchedule(enabled, startHour, minute)
            val label = "%02d:%02d".format(startHour.coerceIn(0, 23), minute.coerceIn(0, 59))
            if (enabled && nextMillis != null) {
                _toastEvents.tryEmit("定时已开启，下次将在 ${formatDateTime(nextMillis)} 自动发送")
            } else {
                _toastEvents.tryEmit("时间已保存为 $label（定时未开启）")
            }
        }
    }

    fun saveMessages(messages: List<String>, randomMode: Boolean) {
        viewModelScope.launch {
            repo.saveMessages(messages, randomMode)
            _toastEvents.tryEmit("发送文案已保存")
        }
    }

    fun triggerManualRun() {
        if (session.value == null) {
            _toastEvents.tryEmit("请先登录抖音账号")
            return
        }
        val selectedCount = conversations.value.count { it.selected }
        if (selectedCount == 0) {
            _toastEvents.tryEmit("请先在「好友」页勾选至少一个有火花的会话")
            return
        }
        if (isRunning.value) {
            _toastEvents.tryEmit("当前已有续火花任务在执行")
            return
        }
        SparkSendService.start(app, "manual")
        _toastEvents.tryEmit("已开始续火花任务")
    }

    fun clearLogs() {
        viewModelScope.launch {
            repo.clearLogs()
            _toastEvents.tryEmit("已清空历史记录（今日防重复额度保留）")
        }
    }

    fun nextScheduledMillis(s: SparkSettings): Long? {
        if (!s.scheduleEnabled) return null
        return SparkScheduler.computeNextTriggerMillis(s.sendStartHour, s.sendMinute, s.lastScheduledRunDate)
    }
}
