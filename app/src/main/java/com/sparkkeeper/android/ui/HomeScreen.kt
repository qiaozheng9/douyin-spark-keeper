package com.sparkkeeper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkkeeper.android.data.ConversationEntity
import com.sparkkeeper.android.data.SparkSettings
import com.sparkkeeper.android.douyin.DouyinSession
import com.sparkkeeper.android.ui.theme.SparkCardBg
import com.sparkkeeper.android.ui.theme.SparkDanger
import com.sparkkeeper.android.ui.theme.SparkDivider
import com.sparkkeeper.android.ui.theme.SparkInk
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPageBg
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPeachBorder
import com.sparkkeeper.android.ui.theme.SparkPrimary
import com.sparkkeeper.android.ui.theme.SparkSuccess
import com.sparkkeeper.android.ui.theme.SparkSuccessBg
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    session: DouyinSession?,
    settings: SparkSettings,
    conversations: List<ConversationEntity>,
    todaySentUids: Set<String>,
    isRunning: Boolean,
    progressText: String,
    isSyncing: Boolean,
    syncHint: String,
    nextScheduledMillis: Long?,
    onOpenLogin: () -> Unit,
    onLogout: () -> Unit,
    onSync: () -> Unit,
    onRunNow: () -> Unit,
    onJumpToFriends: () -> Unit,
    onJumpToSchedule: () -> Unit,
) {
    var showLogoutDialog by remember { mutableStateOf(false) }

    val activeStreaks = conversations.count { it.streakActive }
    val selectedList = conversations.filter { it.selected }
    val pendingToday = selectedList.count { it.uid !in todaySentUids }
    val sentToday = selectedList.count { it.uid in todaySentUids }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SparkPageBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Brand Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(SparkPrimary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.LocalFireDepartment,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(
                        text = "火花管家",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = SparkInk,
                    )
                    Text(
                        text = "纯本地个人开源版 · 无服务器直连",
                        fontSize = 12.sp,
                        color = SparkMuted,
                    )
                }
            }
        }

        // Account Card (Warm Peach)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = SparkPeachBg),
            border = BorderStroke(1.dp, SparkPeachBorder),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (session == null) {
                    Text(
                        text = "尚未绑定抖音账号",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                    Text(
                        text = "点击下方按钮在内置浏览器中登录抖音（支持验证码、密码或扫码），凭据仅使用 Android Keystore 加密保存在本机。",
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        color = SparkMuted,
                    )
                    Button(
                        onClick = onOpenLogin,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SparkPrimary),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("登录抖音账号", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(SparkSuccess),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = session.nickname.ifBlank { "抖音账号 ${session.uid}" },
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SparkInk,
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "UID: ${session.uid}",
                                fontSize = 12.sp,
                                color = SparkMuted,
                            )
                        }
                        Row {
                            TextButton(onClick = onOpenLogin) {
                                Text("重新登录", color = SparkPrimary, fontSize = 13.sp)
                            }
                            TextButton(onClick = { showLogoutDialog = true }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Logout,
                                    contentDescription = "解绑",
                                    tint = SparkDanger,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    // Stats row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        StatChip(
                            modifier = Modifier.weight(1f),
                            label = "有火花会话",
                            value = "$activeStreaks",
                            onClick = onJumpToFriends,
                        )
                        StatChip(
                            modifier = Modifier.weight(1f),
                            label = "已勾选托管",
                            value = "${selectedList.size}",
                            onClick = onJumpToFriends,
                        )
                        StatChip(
                            modifier = Modifier.weight(1f),
                            label = "今日进度",
                            value = "$sentToday/${selectedList.size}",
                            highlight = selectedList.isNotEmpty() && pendingToday == 0,
                            onClick = onJumpToFriends,
                        )
                    }
                }
            }
        }

        // Primary Action Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = SparkCardBg),
            border = BorderStroke(1.dp, SparkDivider),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "快捷执行",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                    if (session != null && selectedList.isNotEmpty()) {
                        Surface(
                            color = if (pendingToday == 0) SparkSuccessBg else SparkPeachBg,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = if (pendingToday == 0) "今日已全部完成" else "今日待发 $pendingToday 人",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (pendingToday == 0) SparkSuccess else SparkPrimary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }

                if (isRunning) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = SparkPrimary,
                            trackColor = SparkPeachBg,
                        )
                        Text(
                            text = progressText.ifBlank { "正在执行续火花任务…" },
                            fontSize = 13.sp,
                            color = SparkPrimary,
                        )
                    }
                }

                if (isSyncing) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = SparkPrimary,
                        )
                        Text(
                            text = syncHint.ifBlank { "正在同步好友…" },
                            fontSize = 13.sp,
                            color = SparkMuted,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onRunNow,
                        enabled = session != null && !isRunning && !isSyncing,
                        modifier = Modifier
                            .weight(1.2f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SparkPrimary),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (isRunning) "执行中…" else "立即续火花",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    OutlinedButton(
                        onClick = onSync,
                        enabled = session != null && !isSyncing && !isRunning,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, SparkDivider),
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp), tint = SparkInk)
                        Spacer(Modifier.width(6.dp))
                        Text("同步好友", fontSize = 14.sp, color = SparkInk)
                    }
                }

                // Message preview
                val previewMsg = settings.customMessages.firstOrNull().orEmpty()
                Text(
                    text = "当前文案：$previewMsg" + if (settings.customMessages.size > 1) "（共 ${settings.customMessages.size} 条）" else "",
                    fontSize = 12.sp,
                    color = SparkMuted,
                )
            }
        }

        // Schedule Summary Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            onClick = onJumpToSchedule,
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = SparkCardBg),
            border = BorderStroke(1.dp, SparkDivider),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Schedule,
                            contentDescription = null,
                            tint = SparkPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "每日自动计划",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SparkInk,
                        )
                    }
                    Surface(
                        color = if (settings.scheduleEnabled) SparkSuccessBg else Color(0xFFF1F3F7),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = if (settings.scheduleEnabled) "运行中" else "未开启",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (settings.scheduleEnabled) SparkSuccess else SparkMuted,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                Text(
                    text = "北京时间 ${settings.windowLabel}" +
                        if (nextScheduledMillis != null) " · 下次预计 ${formatDateTime(nextScheduledMillis)}" else " · 点击配置时段与保活权限",
                    fontSize = 13.sp,
                    color = SparkMuted,
                )

                if (settings.lastRunSummary.isNotBlank()) {
                    Text(
                        text = "最近执行（${formatDateTime(settings.lastRunAtMillis)}）：${settings.lastRunSummary}",
                        fontSize = 12.sp,
                        color = SparkInk,
                    )
                }
            }
        }

        // Safety Bottom-Line Card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            border = BorderStroke(1.dp, SparkDivider),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Default.Shield,
                    contentDescription = null,
                    tint = SparkSuccess,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "开源安全底线保护",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                    Text(
                        text = "• 发送前实时核验，仅向已有火花或恢复期内的会话发送\n• 同一好友/群聊每个北京时间自然日严格最多发 1 条\n• 凭据仅通过 Android Keystore 加密存于本机，不上传任何服务器",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = SparkMuted,
                    )
                }
            }
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text("确认解绑抖音账号？") },
            text = { Text("将删除本机保存的登录凭据和好友缓存，并暂停自动发送任务。今日已发送额度记录会保留以防止重复发送。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        onLogout()
                    },
                ) {
                    Text("确认解绑", color = SparkDanger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun StatChip(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    highlight: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        modifier = modifier,
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = Color.White.copy(alpha = 0.85f),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = if (highlight) SparkSuccess else SparkInk,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                color = SparkMuted,
            )
        }
    }
}

fun formatDateTime(millis: Long): String {
    if (millis <= 0L) return "--"
    val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
    return fmt.format(Date(millis))
}
