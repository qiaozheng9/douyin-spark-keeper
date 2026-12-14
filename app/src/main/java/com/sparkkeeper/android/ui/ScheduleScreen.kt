package com.sparkkeeper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkkeeper.android.data.SparkSettings
import com.sparkkeeper.android.douyin.MAX_CUSTOM_MESSAGE_LENGTH
import com.sparkkeeper.android.ui.theme.SparkCardBg
import com.sparkkeeper.android.ui.theme.SparkDanger
import com.sparkkeeper.android.ui.theme.SparkDivider
import com.sparkkeeper.android.ui.theme.SparkInk
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPageBg
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPrimary
import com.sparkkeeper.android.ui.theme.SparkSuccess

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleScreen(
    settings: SparkSettings,
    nextScheduledMillis: Long?,
    keepAliveState: KeepAliveCheckState,
    onSaveSchedule: (enabled: Boolean, startHour: Int) -> Unit,
    onSaveMessages: (messages: List<String>, randomMode: Boolean) -> Unit,
    onOpenKeepAlive: () -> Unit,
) {
    var selectedHour by remember(settings.sendStartHour) { mutableIntStateOf(settings.sendStartHour) }
    var editingMessageIndex by remember { mutableStateOf<Int?>(null) } // -1 means adding new
    var messageDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SparkPageBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = "定时计划与文案",
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = SparkInk,
        )

        // 1. Hourly window schedule card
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "每日自动续火花",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SparkInk,
                        )
                        Text(
                            text = if (nextScheduledMillis != null) {
                                "下次预计：${formatDateTime(nextScheduledMillis)}（北京时间）"
                            } else {
                                "开启后将在所选小时段内错峰自动唤醒发送一次"
                            },
                            fontSize = 12.sp,
                            color = SparkMuted,
                        )
                    }
                    Switch(
                        checked = settings.scheduleEnabled,
                        onCheckedChange = { enabled -> onSaveSchedule(enabled, selectedHour) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = SparkPrimary),
                    )
                }

                HorizontalDivider(color = SparkDivider)

                Text(
                    text = "选择发送时段（北京时间整点 1 小时窗口）",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = SparkInk,
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (hour in 0..23) {
                        val label = "%02d:00".format(hour)
                        FilterChip(
                            selected = selectedHour == hour,
                            onClick = {
                                selectedHour = hour
                                onSaveSchedule(settings.scheduleEnabled, hour)
                            },
                            label = { Text(label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SparkPeachBg,
                                selectedLabelColor = SparkPrimary,
                            ),
                        )
                    }
                }
            }
        }

        // 2. Custom message card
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "自定义发送文案",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SparkInk,
                        )
                        Text(
                            text = "支持自由编辑多条问候语，每次续火花发送 1 条",
                            fontSize = 12.sp,
                            color = SparkMuted,
                        )
                    }
                    TextButton(
                        onClick = {
                            editingMessageIndex = -1
                            messageDraft = ""
                        },
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp), tint = SparkPrimary)
                        Text("新增", color = SparkPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }

                settings.customMessages.forEachIndexed { idx, msg ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SparkPageBg,
                        border = BorderStroke(1.dp, SparkDivider),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = msg,
                                fontSize = 14.sp,
                                color = SparkInk,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = {
                                    editingMessageIndex = idx
                                    messageDraft = msg
                                },
                                modifier = Modifier.size(36.dp),
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = "编辑", tint = SparkMuted, modifier = Modifier.size(18.dp))
                            }
                            if (settings.customMessages.size > 1) {
                                IconButton(
                                    onClick = {
                                        val next = settings.customMessages.toMutableList().apply { removeAt(idx) }
                                        onSaveMessages(next, settings.randomMessageMode)
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "删除", tint = SparkDanger, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }

                if (settings.customMessages.size > 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("多条文案随机轮换", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = SparkInk)
                            Text("关闭时固定发送第一条文案", fontSize = 12.sp, color = SparkMuted)
                        }
                        Switch(
                            checked = settings.randomMessageMode,
                            onCheckedChange = { random -> onSaveMessages(settings.customMessages, random) },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = SparkPrimary),
                        )
                    }
                }
            }
        }

        // 3. Shortcut card to dedicated KeepAlive tab
        Card(
            modifier = Modifier.fillMaxWidth(),
            onClick = onOpenKeepAlive,
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SparkCardBg),
            border = BorderStroke(1.dp, SparkDivider),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.BatteryChargingFull,
                        contentDescription = null,
                        tint = if (keepAliveState.allKnownReady) SparkSuccess else SparkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "后台防杀与自启动设置",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SparkInk,
                        )
                        Text(
                            text = if (keepAliveState.allKnownReady) {
                                "保活权限已就绪，点击查看详情"
                            } else {
                                "还有 ${keepAliveState.missingCoreCount} 项权限待开启，点击一键配置"
                            },
                            fontSize = 12.sp,
                            color = if (keepAliveState.allKnownReady) SparkSuccess else SparkPrimary,
                        )
                    }
                }
                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = SparkMuted)
            }
        }
    }

    editingMessageIndex?.let { idx ->
        AlertDialog(
            onDismissRequest = { editingMessageIndex = null },
            title = { Text(if (idx == -1) "新增自定义文案" else "编辑文案") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = messageDraft,
                        onValueChange = { if (it.length <= MAX_CUSTOM_MESSAGE_LENGTH) messageDraft = it },
                        placeholder = { Text("输入想发送的续火花问候语") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "${messageDraft.trim().length} / $MAX_CUSTOM_MESSAGE_LENGTH 字",
                        fontSize = 11.sp,
                        color = SparkMuted,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = messageDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            val list = settings.customMessages.toMutableList()
                            if (idx == -1) {
                                list.add(trimmed)
                            } else if (idx in list.indices) {
                                list[idx] = trimmed
                            }
                            onSaveMessages(list, settings.randomMessageMode)
                            editingMessageIndex = null
                        }
                    },
                    enabled = messageDraft.trim().isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = SparkPrimary),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingMessageIndex = null }) {
                    Text("取消")
                }
            },
        )
    }
}
