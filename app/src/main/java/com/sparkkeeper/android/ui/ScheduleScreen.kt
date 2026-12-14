package com.sparkkeeper.android.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sparkkeeper.android.data.SparkSettings
import com.sparkkeeper.android.douyin.MAX_CUSTOM_MESSAGE_LENGTH
import com.sparkkeeper.android.scheduler.AutoStartHelper
import com.sparkkeeper.android.scheduler.AutoStartStatus
import com.sparkkeeper.android.scheduler.SparkScheduler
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
import com.sparkkeeper.android.ui.theme.SparkWarn
import java.time.ZonedDateTime

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduleScreen(
    settings: SparkSettings,
    nextScheduledMillis: Long?,
    onSaveSchedule: (enabled: Boolean, startHour: Int, minute: Int) -> Unit,
    onSaveMessages: (messages: List<String>, randomMode: Boolean) -> Unit,
    onRequestNotificationPermission: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var showTimePicker by remember { mutableStateOf(false) }
    var useKeyboardInput by remember { mutableStateOf(false) }
    var editingMessageIndex by remember { mutableStateOf<Int?>(null) } // -1 means adding new
    var messageDraft by remember { mutableStateOf("") }

    var permRefreshTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permRefreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val hasNotificationPerm = remember(permRefreshTick) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) true
        else ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
    val hasExactAlarmPerm = remember(permRefreshTick) { SparkScheduler.canScheduleExact(context) }
    val ignoringBatteryOpt = remember(permRefreshTick) { isIgnoringBatteryOptimization(context) }
    val autoStartStatus = remember(permRefreshTick) { AutoStartHelper.queryStatus(context) }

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

        // 1. Exact minute schedule card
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
                                "下次触发：${formatDateTime(nextScheduledMillis)}（北京时间）"
                            } else {
                                "开启后将按设定时间准点唤醒发送"
                            },
                            fontSize = 12.sp,
                            color = SparkMuted,
                        )
                    }
                    Switch(
                        checked = settings.scheduleEnabled,
                        onCheckedChange = { enabled ->
                            onSaveSchedule(enabled, settings.sendStartHour, settings.sendMinute)
                        },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = SparkPrimary),
                    )
                }

                HorizontalDivider(color = SparkDivider)

                // Exact HH:mm display + click to edit
                Surface(
                    onClick = { showTimePicker = true },
                    shape = RoundedCornerShape(14.dp),
                    color = SparkPeachBg,
                    border = BorderStroke(1.dp, SparkPeachBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.AccessTime,
                                contentDescription = null,
                                tint = SparkPrimary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("每日发送时间（精确到分钟）", fontSize = 12.sp, color = SparkMuted)
                                Text(
                                    text = settings.windowLabel,
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = SparkInk,
                                )
                            }
                        }
                        Text(
                            text = "点击修改",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SparkPrimary,
                        )
                    }
                }

                // Quick test button: set to 2 minutes from now and enable
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val target = ZonedDateTime.now(SparkScheduler.BEIJING_ZONE)
                                .plusMinutes(2)
                                .withSecond(0)
                                .withNano(0)
                            onSaveSchedule(true, target.hour, target.minute)
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, SparkPrimary),
                    ) {
                        Icon(
                            Icons.Default.Bolt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = SparkPrimary,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("设为 2 分钟后（快速测试）", fontSize = 12.sp, color = SparkPrimary)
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

        // 3. Background reliability / permissions guide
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.BatteryChargingFull,
                        contentDescription = null,
                        tint = SparkPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "定时防杀后台检查",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                }
                Text(
                    text = "平时不常驻耗电，仅在定时点唤醒发送；建议开启以下 4 项权限，划掉后台卡片后也能准点自动发送：",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = SparkMuted,
                )

                PermissionCheckRow(
                    title = "系统通知权限",
                    subtitle = "用于展示发送进度与掉线提醒",
                    granted = hasNotificationPerm,
                    onAction = onRequestNotificationPermission,
                )
                PermissionCheckRow(
                    title = "精确闹钟权限",
                    subtitle = "确保在设定时间准点唤醒",
                    granted = hasExactAlarmPerm,
                    onAction = { openExactAlarmSettings(context) },
                )
                PermissionCheckRow(
                    title = "忽略电池优化",
                    subtitle = "避免熄屏休眠后被系统省电策略拦截",
                    granted = ignoringBatteryOpt,
                    onAction = { openBatteryOptimizationSettings(context) },
                )
                PermissionCheckRow(
                    title = "后台自启动权限",
                    subtitle = "划掉后台任务卡片后仍能到点唤醒（直达系统自启动页）",
                    granted = autoStartStatus == AutoStartStatus.GRANTED,
                    actionLabel = if (autoStartStatus == AutoStartStatus.UNKNOWN) "去设置" else "去开启",
                    onAction = { AutoStartHelper.openAutoStartSettings(context) },
                )
            }
        }
    }

    if (showTimePicker) {
        val pickerState = rememberTimePickerState(
            initialHour = settings.sendStartHour,
            initialMinute = settings.sendMinute,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("选择发送时间（北京时间）", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { useKeyboardInput = !useKeyboardInput }) {
                        Text(if (useKeyboardInput) "切表盘" else "键盘输入", fontSize = 12.sp, color = SparkPrimary)
                    }
                }
            },
            text = {
                if (useKeyboardInput) {
                    TimeInput(state = pickerState)
                } else {
                    TimePicker(state = pickerState)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onSaveSchedule(settings.scheduleEnabled, pickerState.hour, pickerState.minute)
                        showTimePicker = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SparkPrimary),
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text("取消")
                }
            },
        )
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

@Composable
private fun PermissionCheckRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String = "去开启",
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) SparkSuccess else SparkWarn,
                modifier = Modifier.size(18.dp),
            )
            Column {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = SparkInk)
                Text(subtitle, fontSize = 11.sp, color = SparkMuted)
            }
        }
        if (!granted) {
            OutlinedButton(
                onClick = onAction,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, SparkPrimary),
            ) {
                Text(actionLabel, fontSize = 12.sp, color = SparkPrimary)
            }
        } else {
            Text("已就绪", fontSize = 12.sp, color = SparkSuccess, fontWeight = FontWeight.Medium)
        }
    }
}

private fun isIgnoringBatteryOptimization(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openExactAlarmSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:${context.packageName}")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }
}

@SuppressLint("BatteryLife")
private fun openBatteryOptimizationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
        flags = Intent.FLAG_ACTIVITY_NEW_TASK
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        try {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                },
            )
        } catch (_: Exception) {
        }
    }
}
