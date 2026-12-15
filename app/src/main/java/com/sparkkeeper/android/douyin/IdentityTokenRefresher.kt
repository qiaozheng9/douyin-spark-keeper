package com.sparkkeeper.android.douyin

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * Renews `msToken`, `server_cert`, and Douyin's short-lived `identity_security_token` (15-minute TTL)
 * completely on-device without Node.js.
 *
 * Mirrors the production-verified backend flow (`sdk_signer.py` + `login_api_session.py`):
 * 1. Runs SHA-256-pinned `webmssdk` + `bdms` inside an offline sandboxed WebView to capture
 *    the official `mssdk.bytedance.com/web/r/token` payload and refresh `msToken`.
 * 2. Calls `/passport/ticket_guard/get_client_cert/` to refresh `server_cert`, ticket data,
 *    and sync server clock from the HTTP `Date` header.
 * 3. Verifies IM session health (`cmd 203`) so genuine logouts are distinguished from token issues.
 * 4. Signs `/passport/safe/get_identity_security_token/` with fresh `msToken` + `a_bogus`
 *    and server-synced `bd-ticket-guard-*` headers.
 */
class IdentityTokenRefresher(
    private val context: Context,
    private val httpClient: OkHttpClient = DouyinImClient.defaultHttpClient(),
) {
    private val prepareMutex = Mutex()
    private val sdkDir: File
        get() = File(context.filesDir, "douyin-sdk-cache")

    private data class SdkXhrRequest(
        val url: String,
        val method: String,
        val contentType: String,
        val body: String,
    )

    private data class WebViewSignResult(
        val signedUrl: String,
        val sdkRequests: List<SdkXhrRequest>,
    )

    private data class ServerClock(
        val serverEpochSec: Long,
        val capturedAtMs: Long,
    ) {
        fun nowEpochSec(): Long = serverEpochSec + ((System.currentTimeMillis() - capturedAtMs) / 1000L)
    }

    suspend fun refreshIdentity(session: DouyinSession): DouyinSession {
        session.requireSendKeys()
        val cookieMap = LinkedHashMap<String, String>()
        session.cookies.forEach { if (it.name.isNotBlank() && it.value.isNotBlank()) cookieMap[it.name] = it.value }

        val privateKey = TicketSigner.parseEcPrivateKeyPem(session.privateKeyPem)
        val publicB64 = Base64.getEncoder().encodeToString(TicketSigner.publicPointUncompressed(privateKey))
        val clientDataCookie = Base64.getEncoder().encodeToString(
            JSONObject().apply {
                put("bd-ticket-guard-version", 2)
                put("bd-ticket-guard-iteration-version", 1)
                put("bd-ticket-guard-ree-public-key", publicB64)
                put("bd-ticket-guard-web-version", 2)
            }.toString().toByteArray(Charsets.UTF_8),
        )
        // Always refresh ticket-guard client cookies to match the current signing key (mirrors login_api_session.py)
        cookieMap["bd_ticket_guard_client_data"] = clientDataCookie
        cookieMap["bd_ticket_guard_client_web_domain"] = "2"

        // Step 0: Prepare pinned SDK assets and refresh `msToken` via mssdk.bytedance.com/web/r/token
        prepareSdkAssets(session.userAgent)
        refreshMsToken(cookieMap, session.userAgent)

        // Step 1: Refresh server_cert (and capture any refreshed ticket_guard server data + server clock)
        var currentProtect = session.protect
        var serverClock: ServerClock? = null
        val certResponse = requestPassport(
            method = "POST",
            path = CERT_PATH,
            fields = mapOf("server_data" to "1", "aid" to "6383"),
            cookieMap = cookieMap,
            userAgent = session.userAgent,
            signingSession = null,
            signedUrlOverride = null,
            acceptTicket = true,
            expectedPublicB64 = publicB64,
            serverClock = null,
            onServerClock = { serverClock = it },
            onTicketCaptured = { currentProtect = it },
        )
        val newServerCert = certResponse.optString("server_cert", "").ifBlank { session.serverCert }
        if (newServerCert.isBlank()) {
            throw ImApiException("无法获取私信签名证书，请重新登录抖音", halt = true, failureCode = "cert_missing")
        }
        TicketSigner.parseEcPublicKey(newServerCert)

        val updatedSession = session.copy(
            protect = currentProtect,
            serverCert = newServerCert,
            cookies = cookieMap.entries.map { DouyinCookie(it.key, it.value) },
        )

        // Step 2: Verify the IM session itself is still logged in before requesting identity token
        DouyinImClient(updatedSession, httpClient).health()

        // Step 3: Compute `a_bogus` with the freshly refreshed `msToken` inside the offline WebView sandbox
        val identityFields = linkedMapOf(
            "scene" to "web_im",
            "auto_retry_req" to "0",
            "skip_verify" to "false",
            "identity_token_force_get_tag" to "0",
            "id_token_version" to "1.2.10",
        )
        val sig = TicketSigner.requestSignature(
            path = IDENTITY_PATH,
            params = BASE_PASSPORT_PARAMS + identityFields,
            body = null,
            now = serverClock?.let { Instant.ofEpochSecond(it.nowEpochSec()) } ?: Instant.now(),
        )
        val unsignedUrl = buildUrl(IDENTITY_PATH, sig.query)
        val anonymousCookies = cookieMap.filterKeys { it in ANONYMOUS_COOKIE_NAMES }
        val signedResult = signUrlInOffscreenWebView(
            url = unsignedUrl,
            expectedPath = IDENTITY_PATH,
            method = "GET",
            body = "",
            anonymousCookies = anonymousCookies,
            userAgent = session.userAgent,
        )

        // Step 4: Call get_identity_security_token with both `a_bogus` and server-clock-synced `ticket_headers`
        val tokenData = requestPassport(
            method = "GET",
            path = IDENTITY_PATH,
            fields = identityFields,
            cookieMap = cookieMap,
            userAgent = session.userAgent,
            signingSession = updatedSession,
            signedUrlOverride = signedResult.signedUrl,
            precomputedAidHeader = sig.headers["x-tt-passport-aid-sign"],
            acceptTicket = false,
            expectedPublicB64 = publicB64,
            serverClock = serverClock,
            onServerClock = {},
            onTicketCaptured = {},
        )

        val token = tokenData.optString("identity_security_token", "")
        val deviceId = tokenData.opt("device_id")?.toString().orEmpty()
        if (token.isBlank() || token.length > 32768 || deviceId.isBlank()) {
            throw ImApiException("私信身份令牌刷新失败，请重新登录抖音", halt = true, failureCode = "identity_token_failed")
        }

        val tokenWrapper = JSONObject().put("token", token).toString()
        val renewedProtocol = updatedSession.protocol.copy(
            identitySecurityToken = tokenWrapper,
            identitySecurityDeviceId = deviceId,
            identitySecurityAid = "6383",
            identityTokenObtainedAtSec = System.currentTimeMillis() / 1000L,
        )
        return updatedSession.copy(
            cookies = cookieMap.entries.map { DouyinCookie(it.key, it.value) },
            protocol = renewedProtocol,
        )
    }

    /**
     * Refreshes `msToken` via `https://mssdk.bytedance.com/web/r/token` using the SDK's own
     * XHR initialization payload (mirrors `SdkSigner.initialize_token` in backend/douyin/sdk_signer.py).
     */
    private suspend fun refreshMsToken(cookieMap: MutableMap<String, String>, userAgent: String) {
        try {
            val anonymousCookies = cookieMap.filterKeys { it in ANONYMOUS_COOKIE_NAMES }
            val probeResult = signUrlInOffscreenWebView(
                url = "$DOUYIN_ORIGIN$QR_PROBE_PATH?aid=6383",
                expectedPath = QR_PROBE_PATH,
                method = "GET",
                body = "",
                anonymousCookies = anonymousCookies,
                userAgent = userAgent,
            )
            val tokenReq = probeResult.sdkRequests.firstOrNull { req ->
                val parsed = runCatching { req.url.toHttpUrl() }.getOrNull()
                parsed != null &&
                    parsed.scheme == "https" &&
                    parsed.host == "mssdk.bytedance.com" &&
                    parsed.encodedPath == "/web/r/token" &&
                    req.method.equals("POST", ignoreCase = true) &&
                    req.body.length <= 65536
            } ?: return

            withContext(Dispatchers.IO) {
                val mediaType = tokenReq.contentType
                    .takeIf { it.isNotBlank() && !it.contains('\r') && !it.contains('\n') }
                    ?.let { runCatching { it.toMediaType() }.getOrNull() }
                    ?: "text/plain; charset=utf-8".toMediaType()

                val cookieHeader = cookieMap
                    .filterKeys { it in ANONYMOUS_COOKIE_NAMES }
                    .entries.joinToString("; ") { "${it.key}=${it.value}" }

                val reqBuilder = Request.Builder()
                    .url(tokenReq.url)
                    .header("User-Agent", userAgent)
                    .header("Origin", DOUYIN_ORIGIN)
                    .header("Referer", "$DOUYIN_ORIGIN/chat/")
                    .post(tokenReq.body.toByteArray(Charsets.UTF_8).toRequestBody(mediaType))
                if (cookieHeader.isNotBlank()) {
                    reqBuilder.header("Cookie", cookieHeader)
                }

                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val freshToken = resp.header("x-ms-token").orEmpty().trim()
                    if (resp.code == 200 && freshToken.length in 20..8192 &&
                        !freshToken.contains('\r') && !freshToken.contains('\n') && !freshToken.contains(';')
                    ) {
                        cookieMap["msToken"] = freshToken
                    }
                }
            }
        } catch (_: Exception) {
            // Best-effort refresh: if mssdk endpoint fails transiently, keep existing msToken
        }
    }

    private suspend fun prepareSdkAssets(userAgent: String) = prepareMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!sdkDir.exists()) sdkDir.mkdirs()
            for (asset in PINNED_SDK_ASSETS) {
                val target = File(sdkDir, asset.fileName)
                if (target.isFile && sha256Hex(target.readBytes()) == asset.sha256) {
                    continue
                }
                val req = Request.Builder()
                    .url(asset.url)
                    .header("User-Agent", userAgent)
                    .get()
                    .build()
                val data = httpClient.newCall(req).execute().use { resp ->
                    if (resp.code != 200) {
                        throw ImApiException("无法下载抖音安全签名组件（HTTP ${resp.code}）", halt = true, retryable = true)
                    }
                    val bytes = resp.body?.bytes() ?: ByteArray(0)
                    if (bytes.isEmpty() || bytes.size > 1_048_576) {
                        throw ImApiException("安全签名组件大小异常", halt = true)
                    }
                    bytes
                }
                if (sha256Hex(data) != asset.sha256) {
                    throw ImApiException("抖音安全签名组件已更新，请升级应用版本", halt = true, failureCode = "sdk_pin_mismatch")
                }
                val tmp = File(sdkDir, "${asset.fileName}.tmp")
                tmp.writeBytes(data)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(data)
                    tmp.delete()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun signUrlInOffscreenWebView(
        url: String,
        expectedPath: String,
        method: String,
        body: String,
        anonymousCookies: Map<String, String>,
        userAgent: String,
    ): WebViewSignResult {
        val webmssdkJs = withContext(Dispatchers.IO) { File(sdkDir, PINNED_SDK_ASSETS[0].fileName).readText(Charsets.UTF_8) }
        val bdmsJs = withContext(Dispatchers.IO) { File(sdkDir, PINNED_SDK_ASSETS[1].fileName).readText(Charsets.UTF_8) }
        val cookieJson = JSONObject(anonymousCookies).toString()
        val inputJson = JSONObject().apply {
            put("url", url)
            put("expectedPath", expectedPath)
            put("method", method)
            put("body", body)
        }.toString()

        val resultDeferred = CompletableDeferred<WebViewSignResult>()

        withContext(Dispatchers.Main) {
            val webView = WebView(context.applicationContext)
            try {
                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = userAgent
                    allowFileAccess = false
                    allowContentAccess = false
                }
                val bridge = object {
                    @JavascriptInterface
                    fun onSigned(payloadJson: String) {
                        if (resultDeferred.isCompleted) return
                        try {
                            val obj = JSONObject(payloadJson)
                            val signedUrl = obj.optString("url", "")
                            val xhrArr = obj.optJSONArray("sdk_requests") ?: JSONArray()
                            val xhrs = buildList {
                                for (i in 0 until xhrArr.length()) {
                                    val item = xhrArr.optJSONObject(i) ?: continue
                                    add(
                                        SdkXhrRequest(
                                            url = item.optString("url", ""),
                                            method = item.optString("method", "GET"),
                                            contentType = item.optString("contentType", ""),
                                            body = item.optString("body", ""),
                                        ),
                                    )
                                }
                            }
                            resultDeferred.complete(WebViewSignResult(signedUrl, xhrs))
                        } catch (e: Exception) {
                            resultDeferred.completeExceptionally(
                                ImApiException("本地签名解析失败", halt = true, failureCode = "sdk_sign_parse"),
                            )
                        }
                    }

                    @JavascriptInterface
                    fun onError(reason: String) {
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.completeExceptionally(
                                ImApiException("本地签名计算失败：$reason", halt = true, failureCode = "sdk_sign_failed"),
                            )
                        }
                    }
                }
                webView.addJavascriptInterface(bridge, "SparkSignerBridge")
                // Block ALL external network access inside the signing WebView
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }

                val html = buildSignerHtml(
                    webmssdkJs = webmssdkJs,
                    bdmsJs = bdmsJs,
                    cookieJson = cookieJson,
                    inputJson = inputJson,
                )
                webView.loadDataWithBaseURL(
                    "$DOUYIN_ORIGIN/chat/",
                    html,
                    "text/html",
                    "UTF-8",
                    null,
                )

                try {
                    withTimeout(12_000L) {
                        resultDeferred.await()
                    }
                } finally {
                    webView.stopLoading()
                    webView.removeJavascriptInterface("SparkSignerBridge")
                    webView.destroy()
                }
            } catch (e: Exception) {
                webView.destroy()
                throw e
            }
        }

        val result = resultDeferred.await()
        val parsed = result.signedUrl.toHttpUrl()
        if (parsed.scheme != "https" || parsed.host != "www.douyin.com" ||
            parsed.encodedPath != expectedPath || parsed.queryParameter("a_bogus").isNullOrBlank()
        ) {
            throw ImApiException("安全签名结果校验未通过", halt = true, failureCode = "sdk_sign_invalid")
        }
        return result
    }

    private fun buildSignerHtml(
        webmssdkJs: String,
        bdmsJs: String,
        cookieJson: String,
        inputJson: String,
    ): String {
        val safeWebms = webmssdkJs.replace("</script", "<\\/script")
        val safeBdms = bdmsJs.replace("</script", "<\\/script")
        return """
            <!doctype html>
            <html><head><meta charset="utf-8"></head><body>
            <script>
            (function() {
              try {
                // Isolate document.cookie inside this sandbox so stale global WebView cookies never leak in
                var cookieStore = new Map();
                var initialCookies = $cookieJson;
                for (var k in initialCookies) {
                  if (Object.prototype.hasOwnProperty.call(initialCookies, k)) {
                    cookieStore.set(k, String(initialCookies[k]));
                  }
                }
                try {
                  Object.defineProperty(document, 'cookie', {
                    configurable: true,
                    get: function() {
                      var arr = [];
                      cookieStore.forEach(function(v, key) { arr.push(key + '=' + v); });
                      return arr.join('; ');
                    },
                    set: function(val) {
                      var pair = String(val).split(';')[0];
                      var idx = pair.indexOf('=');
                      if (idx > 0) cookieStore.set(pair.slice(0, idx).trim(), pair.slice(idx + 1));
                    }
                  });
                } catch (e) {
                  // Fallback if document.cookie is non-configurable
                  for (var ck in initialCookies) {
                    if (Object.prototype.hasOwnProperty.call(initialCookies, ck)) {
                      document.cookie = ck + '=' + initialCookies[ck] + '; path=/';
                    }
                  }
                }

                window.__sparkSigned = null;
                window.__sparkXhrs = [];
                var expectedPath = ($inputJson).expectedPath;

                // Capture XHR calls (e.g. mssdk.bytedance.com/web/r/token) without letting them hit network
                var OrigXHR = window.XMLHttpRequest;
                function MockXHR() {
                  this.readyState = 0;
                  this.status = 0;
                  this.responseText = '';
                  this._headers = {};
                }
                MockXHR.prototype.open = function(method, url) {
                  this._method = method;
                  try { this._url = new URL(url, 'https://www.douyin.com/chat/').href; } catch (e) { this._url = String(url); }
                  this.readyState = 1;
                };
                MockXHR.prototype.setRequestHeader = function(k, v) {
                  this._headers[String(k).toLowerCase()] = String(v);
                };
                MockXHR.prototype.getAllResponseHeaders = function() { return ''; };
                MockXHR.prototype.getResponseHeader = function() { return null; };
                MockXHR.prototype.addEventListener = function() {};
                MockXHR.prototype.removeEventListener = function() {};
                MockXHR.prototype.abort = function() {};
                MockXHR.prototype.send = function(body) {
                  if (window.__sparkXhrs.length < 16) {
                    window.__sparkXhrs.push({
                      url: this._url || '',
                      method: this._method || 'GET',
                      contentType: this._headers['content-type'] || '',
                      body: typeof body === 'string' ? body : ''
                    });
                  }
                };
                window.XMLHttpRequest = MockXHR;

                window.fetch = function(resource, options) {
                  try {
                    var rawUrl = (typeof resource === 'string') ? resource : (resource && resource.url ? resource.url : '');
                    var abs = new URL(rawUrl, 'https://www.douyin.com/chat/');
                    if (abs.pathname === expectedPath && abs.searchParams.get('a_bogus')) {
                      window.__sparkSigned = abs.href;
                    }
                  } catch (e) {}
                  return Promise.reject(new Error('signing_only'));
                };
              } catch (e) {
                if (window.SparkSignerBridge) window.SparkSignerBridge.onError('bootstrap:' + e);
              }
            })();
            </script>
            <script>$safeWebms</script>
            <script>$safeBdms</script>
            <script>
            (function() {
              try {
                if (window.bdms && typeof window.bdms.init === 'function') {
                  window.bdms.init({ aid: 6383, pageId: 6241, paths: ['^/passport/'], boe: false });
                }
                var input = $inputJson;
                setTimeout(function() {
                  try {
                    var req = window.fetch(input.url, {
                      method: input.method,
                      body: input.method === 'POST' ? input.body : undefined
                    });
                    Promise.resolve(req).catch(function() {}).finally(function() {
                      if (window.__sparkSigned) {
                        window.SparkSignerBridge.onSigned(JSON.stringify({
                          url: window.__sparkSigned,
                          sdk_requests: window.__sparkXhrs || []
                        }));
                      } else {
                        window.SparkSignerBridge.onError('no_a_bogus');
                      }
                    });
                  } catch (e) {
                    window.SparkSignerBridge.onError('invoke:' + e);
                  }
                }, 150);
              } catch (e) {
                if (window.SparkSignerBridge) window.SparkSignerBridge.onError('init:' + e);
              }
            })();
            </script>
            </body></html>
        """.trimIndent()
    }

    private suspend fun requestPassport(
        method: String,
        path: String,
        fields: Map<String, String>,
        cookieMap: MutableMap<String, String>,
        userAgent: String,
        signingSession: DouyinSession?,
        signedUrlOverride: String?,
        precomputedAidHeader: String? = null,
        acceptTicket: Boolean,
        expectedPublicB64: String,
        serverClock: ServerClock?,
        onServerClock: (ServerClock) -> Unit,
        onTicketCaptured: (TicketProtect) -> Unit,
    ): JSONObject = withContext(Dispatchers.IO) {
        val (url, aidSign) = if (signedUrlOverride != null && precomputedAidHeader != null) {
            signedUrlOverride to precomputedAidHeader
        } else {
            val sig = TicketSigner.requestSignature(
                path = path,
                params = if (method == "GET") BASE_PASSPORT_PARAMS + fields else BASE_PASSPORT_PARAMS,
                body = if (method == "POST") fields else null,
                now = serverClock?.let { Instant.ofEpochSecond(it.nowEpochSec()) } ?: Instant.now(),
            )
            buildUrl(path, sig.query) to sig.headers["x-tt-passport-aid-sign"].orEmpty()
        }

        val cookieHeader = cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Origin", DOUYIN_ORIGIN)
            .header("Referer", "$DOUYIN_ORIGIN/chat/")
            .header("Web-Sdk-Version", "1")
            .header("Accept", "application/json, text/javascript")
            .header("Cookie", cookieHeader)
            .header("x-tt-passport-aid-sign", aidSign)
            .header("x-tt-passport-csrf-token", cookieMap["passport_csrf_token"].orEmpty())

        if (signingSession != null) {
            val ts = serverClock?.nowEpochSec() ?: (System.currentTimeMillis() / 1000L)
            for ((k, v) in TicketSigner.ticketHeaders(signingSession, path, ts)) {
                builder.header(k, v)
            }
        }

        if (method == "POST") {
            val form = FormBody.Builder()
            fields.forEach { (k, v) -> form.add(k, v) }
            builder.post(form.build())
        } else {
            builder.get()
        }

        httpClient.newCall(builder.build()).execute().use { resp ->
            resp.header("Date")?.let { dateHeader ->
                runCatching {
                    val sec = ZonedDateTime.parse(dateHeader, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
                    onServerClock(ServerClock(sec, System.currentTimeMillis()))
                }
            }
            captureSetCookies(resp.headers("Set-Cookie"), cookieMap)
            if (acceptTicket) {
                captureTicket(resp.header("bd-ticket-guard-server-data"), cookieMap["bd_ticket_guard_server_data"], expectedPublicB64, onTicketCaptured)
            }
            if (!resp.header("x-tt-verify-passport-decision").isNullOrBlank() ||
                !resp.header("x-vc-bdturing-parameters").isNullOrBlank()
            ) {
                throw ImApiException("抖音要求安全验证，请打开登录页重新完成验证", halt = true, failureCode = "verification_required")
            }
            if (resp.code != 200) {
                throw ImApiException("抖音认证服务返回 HTTP ${resp.code}", halt = true, retryable = true, failureCode = "http_${resp.code}")
            }
            val raw = resp.body?.string().orEmpty()
            val root = try {
                JSONObject(raw)
            } catch (_: Exception) {
                throw ImApiException("抖音认证响应无法解析", halt = true)
            }
            val data = root.optJSONObject("data")
                ?: throw ImApiException("抖音认证响应缺少 data 字段", halt = true)
            val errCode = data.optInt("error_code", 0)
            if (errCode != 0) {
                val stageTag = if (path == CERT_PATH) "证书" else "身份令牌"
                val msg = when (errCode) {
                    2046 -> "抖音触发二次安全验证（2046），请在登录页重新验证"
                    3 -> "登录凭据已失效或${stageTag}校验未通过（错误码 3），请重新登录"
                    else -> "${stageTag}刷新被拒绝（错误码 $errCode），请重新登录"
                }
                throw ImApiException(msg, halt = true, failureCode = "passport_$errCode")
            }
            data
        }
    }

    private fun captureSetCookies(headers: List<String>, cookieMap: MutableMap<String, String>) {
        for (h in headers) {
            val pair = h.substringBefore(';')
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                cookieMap[name] = value
            }
        }
    }

    private fun captureTicket(
        headerVal: String?,
        cookieVal: String?,
        expectedPublicB64: String,
        onCaptured: (TicketProtect) -> Unit,
    ) {
        for (raw in listOfNotNull(headerVal, cookieVal)) {
            if (raw.isBlank() || raw.length > 65536) continue
            try {
                val decodedUrl = URLDecoder.decode(raw, "UTF-8").trim('"')
                val pad = (4 - decodedUrl.length % 4) % 4
                val jsonText = String(Base64.getDecoder().decode(decodedUrl + "=".repeat(pad)), Charsets.UTF_8)
                val obj = JSONObject(jsonText)
                val protect = TicketProtect(
                    ticket = obj.optString("ticket", ""),
                    tsSign = obj.optString("ts_sign", ""),
                    clientCert = obj.optString("client_cert", ""),
                )
                if (!protect.isComplete) continue
                val certPub = if (protect.clientCert.startsWith("pub.")) {
                    protect.clientCert.removePrefix("pub.").trim()
                } else {
                    val pubKey = TicketSigner.parseEcPublicKey(protect.clientCert)
                    val out = ByteArray(65)
                    out[0] = 0x04
                    val x = pubKey.w.affineX.toByteArray()
                    val y = pubKey.w.affineY.toByteArray()
                    System.arraycopy(x, maxOf(0, x.size - 32), out, 1 + maxOf(0, 32 - x.size), minOf(32, x.size))
                    System.arraycopy(y, maxOf(0, y.size - 32), out, 33 + maxOf(0, 32 - y.size), minOf(32, y.size))
                    Base64.getEncoder().encodeToString(out)
                }
                if (certPub == expectedPublicB64) {
                    onCaptured(protect)
                    return
                }
            } catch (_: Exception) {
                continue
            }
        }
    }

    private fun buildUrl(path: String, query: Map<String, String>): String {
        val qs = query.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        return "$DOUYIN_ORIGIN$path?$qs"
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private data class PinnedAsset(val fileName: String, val url: String, val sha256: String)

    companion object {
        const val CERT_PATH = "/passport/ticket_guard/get_client_cert/"
        const val IDENTITY_PATH = "/passport/safe/get_identity_security_token/"
        private const val QR_PROBE_PATH = "/passport/web/get_qrcode/"

        private val ANONYMOUS_COOKIE_NAMES = setOf("msToken", "ttwid", "odin_tt", "__ac_nonce", "__ac_referer")

        private val BASE_PASSPORT_PARAMS = linkedMapOf(
            "aid" to "6383",
            "account_sdk_source" to "web",
            "passport_jssdk_version" to "3.4.9",
            "passport_jssdk_type" to "normal",
            "is_from_ttaccountsdk" to "1",
            "is_from_iesaccountsaas" to "1",
            "language" to "zh",
            "account_app_language" to "zh-CN",
            "device_platform" to "webapp",
            "p_ui" to "2.4.10",
        )

        private val PINNED_SDK_ASSETS = listOf(
            PinnedAsset(
                fileName = "webmssdk.es5.js",
                url = "https://lf-c-flwb.bytetos.com/obj/rc-client-security/c-webmssdk/1.0.0.20/webmssdk.es5.js",
                sha256 = "3c138a74319cf36dd5a63920ecd4624875593c306f2ac68f157a68c465381075",
            ),
            PinnedAsset(
                fileName = "bdms.1.0.1.19-fix.01.js",
                url = "https://lf-c-flwb.bytetos.com/obj/rc-client-security/web/stable/1.0.1.19-fix.01/bdms.js",
                sha256 = "a0e46f84476d63a1fa57bdcb47223e0e545c6ce0c3dacdd2818180dfa087909e",
            ),
        )
    }
}
