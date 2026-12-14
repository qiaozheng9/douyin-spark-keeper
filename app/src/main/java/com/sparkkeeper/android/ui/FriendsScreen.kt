package com.sparkkeeper.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sparkkeeper.android.data.ConversationEntity
import com.sparkkeeper.android.ui.theme.SparkCardBg
import com.sparkkeeper.android.ui.theme.SparkDivider
import com.sparkkeeper.android.ui.theme.SparkInk
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPageBg
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPrimary
import com.sparkkeeper.android.ui.theme.SparkSuccess
import com.sparkkeeper.android.ui.theme.SparkSuccessBg
import com.sparkkeeper.android.ui.theme.SparkWarn
import com.sparkkeeper.android.ui.theme.SparkWarnBg

private enum class FriendFilter(val label: String) {
    STREAKS("火花与恢复期"),
    SELECTED("已勾选"),
    ALL("全部会话"),
}

@Composable
fun FriendsScreen(
    isLoggedIn: Boolean,
    conversations: List<ConversationEntity>,
    todaySentUids: Set<String>,
    isSyncing: Boolean,
    syncHint: String,
    onSync: () -> Unit,
    onToggleSelect: (String, Boolean) -> Unit,
    onSelectAllActive: (Boolean) -> Unit,
    onUpdateAlias: (String, String) -> Unit,
    onOpenLogin: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(FriendFilter.STREAKS) }
    var editingAliasFor by remember { mutableStateOf<ConversationEntity?>(null) }
    var aliasDraft by remember { mutableStateOf("") }

    val filtered = remember(conversations, search, filter) {
        val q = search.trim().lowercase()
        conversations.filter { item ->
            val matchesFilter = when (filter) {
                FriendFilter.STREAKS -> item.streakActive
                FriendFilter.SELECTED -> item.selected
                FriendFilter.ALL -> true
            }
            val matchesQuery = q.isEmpty() ||
                item.nickname.lowercase().contains(q) ||
                item.alias.lowercase().contains(q) ||
                item.uid.lowercase().contains(q)
            matchesFilter && matchesQuery
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SparkPageBg),
    ) {
        // Header + Search
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color.White)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "好友与群聊",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = SparkInk,
                    )
                    Text(
                        text = "仅可勾选已有火花或处于恢复期内的会话",
                        fontSize = 12.sp,
                        color = SparkMuted,
                    )
                }
                TextButton(
                    onClick = if (isLoggedIn) onSync else onOpenLogin,
                    enabled = !isSyncing,
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = SparkPrimary,
                        )
                    } else {
                        Icon(
                            Icons.Default.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = SparkPrimary,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (!isLoggedIn) "去登录" else if (isSyncing) "同步中" else "同步",
                        color = SparkPrimary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            if (isSyncing && syncHint.isNotBlank()) {
                Text(text = syncHint, fontSize = 12.sp, color = SparkPrimary)
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("搜索昵称、备注或 UID", fontSize = 14.sp, color = SparkMuted) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = SparkMuted) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = SparkPrimary,
                    unfocusedBorderColor = SparkDivider,
                    focusedContainerColor = SparkPageBg,
                    unfocusedContainerColor = SparkPageBg,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FriendFilter.entries.forEach { tab ->
                        FilterChip(
                            selected = filter == tab,
                            onClick = { filter = tab },
                            label = { Text(tab.label, fontSize = 12.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = SparkPeachBg,
                                selectedLabelColor = SparkPrimary,
                            ),
                        )
                    }
                }
            }

            if (conversations.any { it.streakActive }) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val activeCount = conversations.count { it.streakActive }
                    val selectedCount = conversations.count { it.selected }
                    Text(
                        text = "火花 $activeCount 个 · 已选 $selectedCount 个",
                        fontSize = 12.sp,
                        color = SparkMuted,
                    )
                    Row {
                        TextButton(onClick = { onSelectAllActive(true) }) {
                            Text("全选火花", fontSize = 12.sp, color = SparkPrimary)
                        }
                        TextButton(onClick = { onSelectAllActive(false) }) {
                            Text("清空", fontSize = 12.sp, color = SparkMuted)
                        }
                    }
                }
            }
        }

        // List
        if (!isLoggedIn) {
            EmptyStateBox("尚未登录抖音", "请先在首页登录抖音账号，再同步好友与群聊")
        } else if (conversations.isEmpty()) {
            EmptyStateBox("暂无会话缓存", "点击右上角「同步」拉取你当前的抖音好友与群聊")
        } else if (filtered.isEmpty()) {
            EmptyStateBox("没有匹配的会话", "可以尝试切换筛选标签或清空搜索词")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(filtered, key = { it.uid }) { item ->
                    ConversationRowCard(
                        item = item,
                        sentToday = item.uid in todaySentUids,
                        onToggle = { checked -> onToggleSelect(item.uid, checked) },
                        onEditAlias = {
                            editingAliasFor = item
                            aliasDraft = item.alias
                        },
                    )
                }
            }
        }
    }

    editingAliasFor?.let { target ->
        AlertDialog(
            onDismissRequest = { editingAliasFor = null },
            title = { Text("设置本地备注") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "原昵称：${target.nickname}",
                        fontSize = 13.sp,
                        color = SparkMuted,
                    )
                    OutlinedTextField(
                        value = aliasDraft,
                        onValueChange = { if (it.length <= 50) aliasDraft = it },
                        placeholder = { Text("输入本地备注，留空则显示原昵称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateAlias(target.uid, aliasDraft)
                        editingAliasFor = null
                    },
                ) {
                    Text("保存", color = SparkPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingAliasFor = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun ConversationRowCard(
    item: ConversationEntity,
    sentToday: Boolean,
    onToggle: (Boolean) -> Unit,
    onEditAlias: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (item.streakActive) SparkCardBg else Color(0xFFFDFDFE),
        ),
        border = BorderStroke(1.dp, if (item.selected) SparkPrimary.copy(alpha = 0.45f) else SparkDivider),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = item.selected,
                onCheckedChange = { onToggle(it) },
                enabled = item.streakActive || item.selected,
                colors = CheckboxDefaults.colors(
                    checkedColor = SparkPrimary,
                    uncheckedColor = SparkMuted,
                ),
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.displayName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (item.streakActive) SparkInk else SparkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.isGroup) {
                        Surface(
                            color = Color(0xFFEEF2FA),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.Group,
                                    contentDescription = null,
                                    modifier = Modifier.size(11.dp),
                                    tint = Color(0xFF4263EB),
                                )
                                Spacer(Modifier.width(2.dp))
                                Text("群聊", fontSize = 10.sp, color = Color(0xFF4263EB))
                            }
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.streakActive) {
                        Surface(
                            color = if (item.isRecoverable) SparkWarnBg else SparkPeachBg,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Default.LocalFireDepartment,
                                    contentDescription = null,
                                    modifier = Modifier.size(12.dp),
                                    tint = if (item.isRecoverable) SparkWarn else SparkPrimary,
                                )
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = if (item.isRecoverable) "恢复期 · ${item.streakDays}天" else "火花 ${item.streakDays} 天",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (item.isRecoverable) SparkWarn else SparkPrimary,
                                )
                            }
                        }
                    } else {
                        Text(
                            text = if (item.streakDays > 0) "火花已熄灭（不可发送）" else "暂无火花（不可发送）",
                            fontSize = 11.sp,
                            color = SparkMuted,
                        )
                    }

                    if (sentToday) {
                        Surface(
                            color = SparkSuccessBg,
                            shape = RoundedCornerShape(999.dp),
                        ) {
                            Text(
                                text = "今日已续",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = SparkSuccess,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            IconButton(onClick = onEditAlias) {
                Icon(
                    Icons.Default.Edit,
                    contentDescription = "编辑备注",
                    tint = SparkMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyStateBox(title: String, subtitle: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(text = title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = SparkInk)
            Text(text = subtitle, fontSize = 13.sp, color = SparkMuted)
        }
    }
}
