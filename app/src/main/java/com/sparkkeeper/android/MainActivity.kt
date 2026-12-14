package com.sparkkeeper.android

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sparkkeeper.android.ui.FriendsScreen
import com.sparkkeeper.android.ui.HomeScreen
import com.sparkkeeper.android.ui.LoginWebViewScreen
import com.sparkkeeper.android.ui.LogsScreen
import com.sparkkeeper.android.ui.ScheduleScreen
import com.sparkkeeper.android.ui.SparkViewModel
import com.sparkkeeper.android.ui.theme.SparkKeeperTheme
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPrimary
import kotlinx.coroutines.launch

private enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("首页", Icons.Default.Home),
    FRIENDS("好友", Icons.Default.People),
    SCHEDULE("计划", Icons.Default.Schedule),
    LOGS("记录", Icons.Default.History),
}

class MainActivity : ComponentActivity() {
    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* handled via lifecycle resume check */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SparkKeeperTheme {
                SparkKeeperRoot(
                    onRequestNotificationPermission = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    },
                    onExitApp = { finish() },
                )
            }
        }
    }
}

@Composable
private fun SparkKeeperRoot(
    onRequestNotificationPermission: () -> Unit,
    onExitApp: () -> Unit,
    vm: SparkViewModel = viewModel(),
) {
    val session by vm.session.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val todaySentUids by vm.todaySentUids.collectAsStateWithLifecycle()
    val logs by vm.logs.collectAsStateWithLifecycle()
    val isRunning by vm.isRunning.collectAsStateWithLifecycle()
    val progressText by vm.progressText.collectAsStateWithLifecycle()
    val isSyncing by vm.isSyncing.collectAsStateWithLifecycle()
    val syncHint by vm.syncHint.collectAsStateWithLifecycle()

    var currentTab by remember { mutableStateOf(MainTab.HOME) }
    var showLoginScreen by remember { mutableStateOf(false) }
    var lastBackPressAt by remember { mutableLongStateOf(0L) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        vm.toastEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    if (showLoginScreen) {
        LoginWebViewScreen(
            onBack = { showLoginScreen = false },
            onSessionCaptured = { captured, onDone, onErr ->
                vm.completeWebViewLogin(captured, onDone, onErr)
            },
        )
        return
    }

    // Intercept system back button:
    // - On non-home tabs: navigate back to Home tab first.
    // - On Home tab: require double-press within 2 seconds to exit.
    BackHandler {
        if (currentTab != MainTab.HOME) {
            currentTab = MainTab.HOME
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressAt < 2_000L) {
                onExitApp()
            } else {
                lastBackPressAt = now
                scope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message = "再按一次返回键退出火花管家",
                        duration = SnackbarDuration.Short,
                    )
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = SparkPrimary,
                            selectedTextColor = SparkPrimary,
                            indicatorColor = SparkPeachBg,
                            unselectedIconColor = SparkMuted,
                            unselectedTextColor = SparkMuted,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (currentTab) {
                MainTab.HOME -> HomeScreen(
                    session = session,
                    settings = settings,
                    conversations = conversations,
                    todaySentUids = todaySentUids,
                    isRunning = isRunning,
                    progressText = progressText,
                    isSyncing = isSyncing,
                    syncHint = syncHint,
                    nextScheduledMillis = vm.nextScheduledMillis(settings),
                    onOpenLogin = { showLoginScreen = true },
                    onLogout = { vm.logout() },
                    onSync = { vm.syncConversations() },
                    onRunNow = { vm.triggerManualRun() },
                    onJumpToFriends = { currentTab = MainTab.FRIENDS },
                    onJumpToSchedule = { currentTab = MainTab.SCHEDULE },
                )
                MainTab.FRIENDS -> FriendsScreen(
                    isLoggedIn = session != null,
                    conversations = conversations,
                    todaySentUids = todaySentUids,
                    isSyncing = isSyncing,
                    syncHint = syncHint,
                    onSync = { vm.syncConversations() },
                    onToggleSelect = { uid, checked -> vm.toggleSelect(uid, checked) },
                    onSelectAllActive = { selected -> vm.selectAllActive(selected) },
                    onUpdateAlias = { uid, alias -> vm.updateAlias(uid, alias) },
                    onOpenLogin = { showLoginScreen = true },
                )
                MainTab.SCHEDULE -> ScheduleScreen(
                    settings = settings,
                    nextScheduledMillis = vm.nextScheduledMillis(settings),
                    onSaveSchedule = { enabled, hour, minute -> vm.saveSchedule(enabled, hour, minute) },
                    onSaveMessages = { msgs, random -> vm.saveMessages(msgs, random) },
                    onRequestNotificationPermission = onRequestNotificationPermission,
                )
                MainTab.LOGS -> LogsScreen(
                    logs = logs,
                    onClearLogs = { vm.clearLogs() },
                )
            }
        }
    }
}
