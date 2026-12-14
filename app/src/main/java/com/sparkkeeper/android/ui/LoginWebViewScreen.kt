package com.sparkkeeper.android.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.viewinterop.AndroidView
import com.sparkkeeper.android.douyin.DEFAULT_DESKTOP_UA
import com.sparkkeeper.android.douyin.DOUYIN_IM_ORIGIN
import com.sparkkeeper.android.douyin.DOUYIN_ORIGIN
import com.sparkkeeper.android.douyin.DouyinSession
import com.sparkkeeper.android.douyin.WebViewCredentialExtractor
import com.sparkkeeper.android.ui.theme.SparkInk
import com.sparkkeeper.android.ui.theme.SparkMuted
import com.sparkkeeper.android.ui.theme.SparkPeachBg
import com.sparkkeeper.android.ui.theme.SparkPrimary
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginWebViewScreen(
    onBack: () -> Unit,
    onSessionCaptured: (DouyinSession, onDone: () -> Unit, onError: (String) -> Unit) -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var statusBanner by remember { mutableStateOf("支持手机号验证码、密码或扫码登录，若弹出滑块验证请直接完成") }
    var isVerifying by remember { mutableStateOf(false) }
    var verifyAttemptedBinding by remember { mutableStateOf("") }

    fun probeCredentials(manualTrigger: Boolean) {
        val wv = webViewRef ?: return
        if (isVerifying) return
        val cm = CookieManager.getInstance()
        val cookies = WebViewCredentialExtractor.mergeCookies(
            WebViewCredentialExtractor.parseCookieHeader(cm.getCookie(DOUYIN_ORIGIN), ".douyin.com"),
            WebViewCredentialExtractor.parseCookieHeader(cm.getCookie(DOUYIN_IM_ORIGIN), ".douyin.com"),
        )
        wv.evaluateJavascript(WebViewCredentialExtractor.LOCAL_STORAGE_EXTRACT_JS) { rawJs ->
            if (isVerifying) return@evaluateJavascript
            val state = WebViewCredentialExtractor.extract(
                cookies = cookies,
                localStoragePayloadJson = rawJs ?: "",
                userAgent = DEFAULT_DESKTOP_UA,
            )
            when {
                state.session != null -> {
                    val binding = state.session.bindingHash()
                    if (!manualTrigger && binding == verifyAttemptedBinding) return@evaluateJavascript
                    verifyAttemptedBinding = binding
                    isVerifying = true
                    statusBanner = "已获取登录凭据，正在校验私信接口与初始化签名…"
                    onSessionCaptured(
                        state.session,
                        {
                            isVerifying = false
                            onBack()
                        },
                        { err ->
                            isVerifying = false
                            statusBanner = "校验未通过：$err（可完成验证后点击「检测状态」）"
                        },
                    )
                }
                state.hasSessionCookie && !state.hasSigningKeys -> {
                    statusBanner = "已检测到登录态，正在等待抖音聊天页生成签名凭据…（可点击页面进入私信或稍候）"
                }
                manualTrigger -> {
                    statusBanner = "尚未检测到完整登录态，请先在下方网页完成抖音登录"
                }
            }
        }
    }

    // Periodically check whether login + localStorage signing keys are ready
    LaunchedEffect(Unit) {
        while (true) {
            delay(2_200L)
            if (!isVerifying) {
                probeCredentials(manualTrigger = false)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.stopLoading()
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "登录抖音账号",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SparkInk,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { webViewRef?.reload() }, enabled = !isVerifying) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    TextButton(
                        onClick = { probeCredentials(manualTrigger = true) },
                        enabled = !isVerifying,
                    ) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = SparkPrimary,
                        )
                        Text(" 检测状态", color = SparkPrimary, fontWeight = FontWeight.Medium)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            Surface(
                color = SparkPeachBg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = SparkPrimary,
                        )
                    }
                    Text(
                        text = statusBanner,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = if (isVerifying) SparkPrimary else SparkMuted,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(Color.White),
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            val cm = CookieManager.getInstance()
                            cm.setAcceptCookie(true)
                            cm.setAcceptThirdPartyCookies(this, true)

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                databaseEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                builtInZoomControls = true
                                displayZoomControls = false
                                userAgentString = DEFAULT_DESKTOP_UA
                            }
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    // Prevent deep-linking out to Douyin native app so login stays inside WebView
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    CookieManager.getInstance().flush()
                                    probeCredentials(manualTrigger = false)
                                }
                            }
                            loadUrl("$DOUYIN_ORIGIN/chat/")
                            webViewRef = this
                        }
                    },
                )
            }
        }
    }
}
