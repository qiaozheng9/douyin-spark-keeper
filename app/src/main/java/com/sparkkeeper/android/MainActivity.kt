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
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sparkkeeper.android.scheduler.AutoStartHelper
import com.sparkkeeper.android.ui.FriendsScreen
import com.sparkkeeper.android.ui.HomeScreen
import com.sparkkeeper.android.ui.KeepAliveCheckState
import com.sparkkeeper.android.ui.KeepAliveScreen
import com.sparkkeeper.android.ui.KeepAliveStep
import com.sparkkeeper.android.ui.LoginWebViewScreen
import com.sparkkeeper.android.ui.LogsScreen
import com.sparkkeeper.android.ui.ScheduleScreen
import com.sparkkeeper.android.ui.SparkViewModel
import com.sparkkeeper.android.ui.openBatteryOptimizationSettings
import com.sparkkeeper.android.ui.openExactAlarmSettings
import com.sparkkeeper.android.ui.theme.SparkKeeperTheme
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPrimary
import kotlinx.coroutines.launch

private enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("首页", Icons.Default.Home),
    FRIENDS("好友", Icons.Default.People),
    SCHEDULE("计划", Icons.Default.Schedule),
    KEEP_ALIVE("保活", Icons.Default.BatteryChargingFull),
    LOGS("记录", Icons.Default.History),
}

class MainActivity : ComponentActivity() {
    private var onNotifResult: (() -> Unit)? = null

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        onNotifResult?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SparkKeeperTheme {
                SparkKeeperRoot(
                    onRequestNotificationPermission = { afterResult ->
                        onNotifResult = afterResult
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            afterResult()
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
    onRequestNotificationPermission: (afterResult: () -> Unit) -> Unit,
    onExitApp: () -> Unit,
    vm: SparkViewModel = viewModel(),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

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

    var permRefreshTick by remember { mutableIntStateOf(0) }
    val keepAliveState = remember(permRefreshTick) { KeepAliveCheckState.inspect(context) }

    // Guided setup wizard state (steps sequentially through missing background permissions)
    var guidedWizardActive by remember { mutableStateOf(false) }
    var lastLaunchedStep by remember { mutableStateOf<KeepAliveStep?>(null) }
    var startupPromptShown by remember { mutableStateOf(false) }
    var showStartupKeepAliveDialog by remember { mutableStateOf(false) }

    fun launchStep(step: KeepAliveStep) {
        lastLaunchedStep = step
        when (step) {
            KeepAliveStep.NOTIFICATION -> onRequestNotificationPermission {
                permRefreshTick++
            }
            KeepAliveStep.BATTERY -> openBatteryOptimizationSettings(context)
            KeepAliveStep.EXACT_ALARM -> openExactAlarmSettings(context)
            KeepAliveStep.AUTO_START -> AutoStartHelper.openAutoStartSettings(context)
        }
    }

    fun startOrContinueGuidedSetup() {
        val fresh = KeepAliveCheckState.inspect(context)
        val next = fresh.nextMissingStep()
        if (next == null) {
            guidedWizardActive = false
            lastLaunchedStep = null
            scope.launch {
                snackbarHostState.showSnackbar("定时防杀后台权限已全部就绪")
            }
        } else {
            guidedWizardActive = true
            launchStep(next)
        }
    }

    // Show one-tap guided setup prompt automatically when opening the app if permissions are missing
    LaunchedEffect(Unit) {
        if (!startupPromptShown && !KeepAliveCheckState.inspect(context).allKnownReady) {
            startupPromptShown = true
            showStartupKeepAliveDialog = true
        }
    }

    // Refresh permission status on resume and advance guided wizard if active
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permRefreshTick++
                if (guidedWizardActive) {
                    val fresh = KeepAliveCheckState.inspect(context)
                    val next = fresh.nextMissingStep()
                    if (next == null) {
                        guidedWizardActive = false
                        lastLaunchedStep = null
                        scope.launch {
                            snackbarHostState.showSnackbar("太棒了！防杀后台权限已全部就绪")
                        }
                    } else if (next != lastLaunchedStep) {
                        launchStep(next)
                    } else {
                        // User backed out without enabling the last step; pause wizard to avoid loops
                        guidedWizardActive = false
                        lastLaunchedStep = null
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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
                        icon = {
                            if (tab == MainTab.KEEP_ALIVE && keepAliveState.missingCoreCount > 0) {
                                BadgedBox(
                                    badge = {
                                        Badge(containerColor = SparkPrimary) {
                                            Text("${keepAliveState.missingCoreCount}", color = Color.White)
                                        }
                                    },
                                ) {
                                    Icon(tab.icon, contentDescription = tab.label)
                                }
                            } else {
                                Icon(tab.icon, contentDescription = tab.label)
                            }
                        },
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
                    keepAliveState = keepAliveState,
                    onSaveSchedule = { enabled, hour -> vm.saveSchedule(enabled, hour) },
                    onSaveMessages = { msgs, random -> vm.saveMessages(msgs, random) },
                    onOpenKeepAlive = { currentTab = MainTab.KEEP_ALIVE },
                )
                MainTab.KEEP_ALIVE -> KeepAliveScreen(
                    state = keepAliveState,
                    guidedWizardActive = guidedWizardActive,
                    onStartGuidedSetup = { startOrContinueGuidedSetup() },
                    onRequestNotificationPermission = {
                        onRequestNotificationPermission { permRefreshTick++ }
                    },
                )
                MainTab.LOGS -> LogsScreen(
                    logs = logs,
                    onClearLogs = { vm.clearLogs() },
                )
            }
        }
    }

    if (showStartupKeepAliveDialog) {
        AlertDialog(
            onDismissRequest = { showStartupKeepAliveDialog = false },
            title = { Text("一键开启防杀后台权限") },
            text = {
                Text(
                    "检测到还有 ${keepAliveState.missingCoreCount} 项定时防杀后台权限未开启。\n\n" +
                        "由于 Android 系统安全限制，应用无法在后台偷偷修改这些开关。点击「立即一键引导」后，将按顺序带你逐项点开（约 10 秒完成），以后划掉后台也能自动续火花。",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showStartupKeepAliveDialog = false
                        currentTab = MainTab.KEEP_ALIVE
                        startOrContinueGuidedSetup()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = SparkPrimary),
                ) {
                    Text("立即一键引导")
                }
            },
            dismissButton = {
                TextButton(onClick = { showStartupKeepAliveDialog = false }) {
                    Text("稍后再说")
                }
            },
        )
    }
}
