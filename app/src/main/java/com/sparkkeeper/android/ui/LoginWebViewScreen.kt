package com.sparkkeeper.android.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.LinearProgressIndicator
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
import java.io.ByteArrayInputStream

/**
 * Helper JS injected into the Douyin web page to:
 * 1) Mute/pause noisy background recommendation videos.
 * 2) Automatically open the login modal if user is not logged in yet.
 * 3) Center & scale the desktop login modal so it fits comfortably on a portrait phone screen.
 */
private val LOGIN_HELPER_JS = """
    (function() {
      try {
        // 1. Mute and pause background videos
        document.querySelectorAll('video').forEach(function(v) {
          try { v.muted = true; v.pause(); } catch(e) {}
        });
        // 2. Inject mobile-friendly CSS for the login modal once
        if (!document.getElementById('spark-login-fit-css')) {
          var style = document.createElement('style');
          style.id = 'spark-login-fit-css';
          style.textContent = [
            'video { visibility: hidden !important; pointer-events: none !important; }',
            '[id*="login-full-panel"], [class*="login-panel"], [id*="login-pannel"], .web-login-modal, .dy-account-close ~ div {',
            '  max-width: 96vw !important;',
            '}'
          ].join('\n');
          (document.head || document.documentElement).appendChild(style);
        }
        // 3. Click the "登录" button automatically if no login modal / input is visible yet
        var hasLoginInput = document.querySelector('input[type="tel"], input[placeholder*="手机号"], input[placeholder*="验证码"], [class*="web-login"], [id*="login-pannel"], [class*="qrcode"]');
        if (!hasLoginInput) {
          var buttons = Array.prototype.slice.call(document.querySelectorAll('button, [role="button"], a'));
          for (var i = 0; i < buttons.length; i++) {
            var txt = (buttons[i].innerText || '').trim();
            if (txt === '登录' || txt === '扫码登录' || txt === '立即登录') {
              buttons[i].click();
              break;
            }
          }
        }
      } catch (e) {}
    })();
""".trimIndent()

private fun isBackgroundVideoRequest(url: String): Boolean {
    val lower = url.lowercase()
    return lower.contains("/video/tos/") ||
        lower.contains(".mp4") ||
        lower.contains(".m3u8") ||
        lower.contains(".flv") ||
        lower.contains("v26-web.douyinvod.com") ||
        lower.contains("v3-web.douyinvod.com") ||
        lower.contains("v5-dy-o-abtest") ||
        lower.contains("douyinvod.com")
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginWebViewScreen(
    onBack: () -> Unit,
    onSessionCaptured: (DouyinSession, onDone: () -> Unit, onError: (String) -> Unit) -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var statusBanner by remember { mutableStateOf("正在打开抖音登录页（如开着海外 VPN 可能导致加载慢，建议直连国内网络）") }
    var isVerifying by remember { mutableStateOf(false) }
    var verifyAttemptedBinding by remember { mutableStateOf("") }
    var redirectedToChatAfterLogin by remember { mutableStateOf(false) }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBack()
        }
    }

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
                            statusBanner = "校验未通过：$err（完成验证后可点右上角「检测状态」）"
                        },
                    )
                }
                state.hasSessionCookie && !state.hasSigningKeys -> {
                    statusBanner = "检测到已登录，正在进入私信页生成签名凭据…"
                    val currentUrl = wv.url.orEmpty()
                    if (!redirectedToChatAfterLogin && !currentUrl.contains("/chat")) {
                        redirectedToChatAfterLogin = true
                        wv.loadUrl("$DOUYIN_ORIGIN/chat")
                    }
                }
                else -> {
                    // Gently ensure login dialog is popped up and video stays muted
                    wv.evaluateJavascript(LOGIN_HELPER_JS, null)
                    if (manualTrigger) {
                        statusBanner = "尚未检测到完整登录态，请先在下方网页完成抖音登录"
                    }
                }
            }
        }
    }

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
            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp),
                    color = SparkPrimary,
                    trackColor = SparkPeachBg,
                )
            }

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
                    if (isVerifying || loadProgress in 1..99) {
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
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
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
                                mediaPlaybackRequiresUserGesture = true
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                cacheMode = WebSettings.LOAD_DEFAULT
                                userAgentString = DEFAULT_DESKTOP_UA
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                    if (newProgress == 100 && !isVerifying && statusBanner.startsWith("正在打开")) {
                                        statusBanner = "支持手机号验证码、密码或扫码登录；若弹出滑块请直接滑动验证"
                                    }
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    // Prevent deep-linking out to Douyin native app
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString().orEmpty()
                                    if (isBackgroundVideoRequest(url)) {
                                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                    }
                                    return super.shouldInterceptRequest(view, request)
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame == true) {
                                        val desc = error?.description?.toString().orEmpty()
                                        statusBanner = "页面加载失败（$desc），请检查网络或暂时关闭 VPN 后点右上角刷新"
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    CookieManager.getInstance().flush()
                                    view?.evaluateJavascript(LOGIN_HELPER_JS, null)
                                    probeCredentials(manualTrigger = false)
                                }
                            }
                            loadUrl("$DOUYIN_ORIGIN/user/self")
                            webViewRef = this
                        }
                    },
                )
            }
        }
    }
}
