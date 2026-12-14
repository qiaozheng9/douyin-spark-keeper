package com.sparkkeeper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkkeeper.android.data.SendLogEntity
import com.sparkkeeper.android.ui.theme.SparkCardBg
import com.sparkkeeper.android.ui.theme.SparkDanger
import com.sparkkeeper.android.ui.theme.SparkDangerBg
import com.sparkkeeper.android.ui.theme.SparkDivider
import com.sparkkeeper.android.ui.theme.SparkInk
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPageBg
import com.sparkkeeper.android.ui.theme.SparkSuccess
import com.sparkkeeper.android.ui.theme.SparkSuccessBg
import com.sparkkeeper.android.ui.theme.SparkWarn
import com.sparkkeeper.android.ui.theme.SparkWarnBg

@Composable
fun LogsScreen(
    logs: List<SendLogEntity>,
    onClearLogs: () -> Unit,
) {
    var showClearDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SparkPageBg),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "发送记录",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = SparkInk,
                )
                Text(
                    text = "保留最近 300 条逐条执行结果",
                    fontSize = 12.sp,
                    color = SparkMuted,
                )
            }
            if (logs.isNotEmpty()) {
                TextButton(onClick = { showClearDialog = true }) {
                    Text("清空记录", color = SparkMuted, fontSize = 13.sp)
                }
            }
        }

        if (logs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "还没有发送记录",
                    fontSize = 15.sp,
                    color = SparkMuted,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(logs, key = { it.id }) { item ->
                    LogItemCard(item)
                }
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("清空历史记录？") },
            text = { Text("仅清理显示的历史日志；今日已发送的防重复额度记录会保留，不会导致重复发送。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDialog = false
                        onClearLogs()
                    },
                ) {
                    Text("清空", color = SparkDanger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun LogItemCard(item: SendLogEntity) {
    val (statusLabel, fg, bg) = when (item.status) {
        "sent" -> Triple("成功", SparkSuccess, SparkSuccessBg)
        "skipped" -> Triple("已跳过", SparkMuted, Color(0xFFF1F3F7))
        "uncertain" -> Triple("待核对", SparkWarn, SparkWarnBg)
        else -> Triple("失败", SparkDanger, SparkDangerBg)
    }
    val triggerLabel = if (item.trigger == "scheduled") "定时" else "手动"

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SparkCardBg),
        border = BorderStroke(1.dp, SparkDivider),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = item.friendName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = SparkInk,
                    modifier = Modifier.weight(1f),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$triggerLabel · ${formatDateTime(item.createdAtMillis)}",
                        fontSize = 11.sp,
                        color = SparkMuted,
                    )
                    Surface(color = bg, shape = RoundedCornerShape(999.dp)) {
                        Text(
                            text = statusLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = fg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            if (item.message.isNotBlank()) {
                Text(
                    text = "内容：「${item.message}」",
                    fontSize = 13.sp,
                    color = SparkInk,
                )
            }
            Text(
                text = item.detail,
                fontSize = 12.sp,
                color = SparkMuted,
            )
        }
    }
}
