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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.sparkkeeper.android.scheduler.AutoStartHelper
import com.sparkkeeper.android.scheduler.AutoStartStatus
import com.sparkkeeper.android.scheduler.SparkScheduler
import com.sparkkeeper.android.ui.theme.SparkCardBg
import com.sparkkeeper.android.ui.theme.SparkDivider
import com.sparkkeeper.android.ui.theme.SparkInk
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPageBg
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPeachBorder
import com.sparkkeeper.android.ui.theme.SparkPrimary
import com.sparkkeeper.android.ui.theme.SparkSuccess
import com.sparkkeeper.android.ui.theme.SparkSuccessBg
import com.sparkkeeper.android.ui.theme.SparkWarn

data class KeepAliveCheckState(
    val hasNotification: Boolean,
    val hasExactAlarm: Boolean,
    val ignoringBatteryOpt: Boolean,
    val autoStartStatus: AutoStartStatus,
) {
    val autoStartReady: Boolean get() = autoStartStatus == AutoStartStatus.GRANTED

    val missingCoreCount: Int
        get() {
            var count = 0
            if (!hasNotification) count++
            if (!hasExactAlarm) count++
            if (!ignoringBatteryOpt) count++
            if (autoStartStatus == AutoStartStatus.DENIED) count++
            return count
        }

    val readyCount: Int
        get() {
            var count = 0
            if (hasNotification) count++
            if (hasExactAlarm) count++
            if (ignoringBatteryOpt) count++
            if (autoStartReady) count++
            return count
        }

    val allKnownReady: Boolean
        get() = hasNotification && hasExactAlarm && ignoringBatteryOpt && autoStartStatus != AutoStartStatus.DENIED

    fun nextMissingStep(): KeepAliveStep? = when {
        !hasNotification -> KeepAliveStep.NOTIFICATION
        !ignoringBatteryOpt -> KeepAliveStep.BATTERY
        !hasExactAlarm -> KeepAliveStep.EXACT_ALARM
        autoStartStatus == AutoStartStatus.DENIED -> KeepAliveStep.AUTO_START
        else -> null
    }

    companion object {
        fun inspect(context: Context): KeepAliveCheckState {
            val hasNotif = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                true
            } else {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            }
            val exact = SparkScheduler.canScheduleExact(context)
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val battery = pm.isIgnoringBatteryOptimizations(context.packageName)
            val autoStart = AutoStartHelper.queryStatus(context)
            return KeepAliveCheckState(
                hasNotification = hasNotif,
                hasExactAlarm = exact,
                ignoringBatteryOpt = battery,
                autoStartStatus = autoStart,
            )
        }
    }
}

enum class KeepAliveStep(val label: String) {
    NOTIFICATION("系统通知权限"),
    BATTERY("忽略电池优化"),
    EXACT_ALARM("精确闹钟权限"),
    AUTO_START("后台自启动权限"),
}

@Composable
fun KeepAliveScreen(
    state: KeepAliveCheckState,
    guidedWizardActive: Boolean,
    onStartGuidedSetup: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SparkPageBg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column {
            Text(
                text = "后台保活与权限",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = SparkInk,
            )
            Text(
                text = "平时零常驻耗电，开启以下权限即可确保划掉后台也能准点发送",
                fontSize = 12.sp,
                color = SparkMuted,
            )
        }

        // Summary hero card
        val isAllReady = state.allKnownReady
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = if (isAllReady) SparkSuccessBg else SparkPeachBg),
            border = BorderStroke(1.dp, if (isAllReady) SparkSuccess.copy(alpha = 0.3f) else SparkPeachBorder),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (isAllReady) Icons.Default.CheckCircle else Icons.Default.Shield,
                        contentDescription = null,
                        tint = if (isAllReady) SparkSuccess else SparkPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isAllReady) {
                                "定时防杀后台已就绪"
                            } else {
                                "还有 ${state.missingCoreCount} 项权限待开启"
                            },
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = SparkInk,
                        )
                        Text(
                            text = if (isAllReady) {
                                if (state.autoStartStatus == AutoStartStatus.UNKNOWN) {
                                    "系统核心权限已就绪；如使用国产定制系统，建议顺手检查下方自启动开关。"
                                } else {
                                    "4 项保活权限全部通过，划掉多任务卡片或息屏均可按时自动续火花。"
                                }
                            } else {
                                "Android 系统不允许应用静默修改权限，点击下方按钮可按顺序一键引导你逐项点开。"
                            },
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = SparkMuted,
                        )
                    }
                }

                if (!isAllReady) {
                    Button(
                        onClick = onStartGuidedSetup,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = SparkPrimary),
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (guidedWizardActive) "继续配置下一项权限" else "一键依次开启剩余权限",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // Individual permission cards
        KeepAliveItemCard(
            index = 1,
            title = "系统通知权限",
            subtitle = "发送时展示静音进度条，以及完成/掉线提醒",
            granted = state.hasNotification,
            onAction = onRequestNotificationPermission,
        )

        KeepAliveItemCard(
            index = 2,
            title = "忽略电池优化（无限制）",
            subtitle = "防止手机熄屏休眠后被省电策略延迟或拦截唤醒",
            granted = state.ignoringBatteryOpt,
            onAction = { openBatteryOptimizationSettings(context) },
        )

        KeepAliveItemCard(
            index = 3,
            title = "精确闹钟权限",
            subtitle = "确保系统在你设定的北京时间时段内准点唤醒发送",
            granted = state.hasExactAlarm,
            onAction = { openExactAlarmSettings(context) },
        )

        KeepAliveItemCard(
            index = 4,
            title = "后台自启动权限",
            subtitle = "在任务管理器上滑关掉后台卡片后，系统仍允许闹钟自动拉起（直达系统自启动页）",
            granted = state.autoStartReady,
            actionLabel = if (state.autoStartStatus == AutoStartStatus.UNKNOWN) "去设置" else "去开启",
            onAction = { AutoStartHelper.openAutoStartSettings(context) },
        )

        // Notes card
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SparkCardBg),
            border = BorderStroke(1.dp, SparkDivider),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = null,
                    tint = SparkMuted,
                    modifier = Modifier.size(18.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "关于省电与防杀说明",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                    Text(
                        text = "• 开启“无限制/自启动”并不会让 App 平时常驻耗电，平时完全休眠，每天仅发消息时唤醒几十秒。\n• 划掉多任务卡片不影响定时，但请勿在系统设置里点击「强行停止」，否则系统会清空所有定时闹钟。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = SparkMuted,
                    )
                }
            }
        }
    }
}

@Composable
private fun KeepAliveItemCard(
    index: Int,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String = "去开启",
    onAction: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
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
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (granted) SparkSuccess else SparkWarn,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "$index. $title",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = SparkMuted,
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            if (granted) {
                Surface(
                    color = SparkSuccessBg,
                    shape = RoundedCornerShape(999.dp),
                ) {
                    Text(
                        text = "已就绪",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = SparkSuccess,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            } else {
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, SparkPrimary),
                ) {
                    Text(actionLabel, fontSize = 12.sp, color = SparkPrimary, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

fun openExactAlarmSettings(context: Context) {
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
fun openBatteryOptimizationSettings(context: Context) {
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
