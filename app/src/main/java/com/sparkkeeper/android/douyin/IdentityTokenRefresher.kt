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
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

/**
 * Renews server_cert and Douyin's short-lived `identity_security_token` (15-minute TTL)
 * completely on-device without Node.js.
 *
 * Uses the same two SHA-256-pinned public web security scripts as the verified backend
 * (`webmssdk.es5.js` + `bdms.1.0.1.19-fix.01.js`) inside an offline, sandboxed offscreen WebView
 * strictly to compute the `a_bogus` query parameter; all network requests are blocked inside the
 * signing WebView and performed explicitly via OkHttp with strict host/path allowlists.
 */
class IdentityTokenRefresher(
    private val context: Context,
    private val httpClient: OkHttpClient = DouyinImClient.defaultHttpClient(),
) {
    private val prepareMutex = Mutex()
    private val sdkDir: File
        get() = File(context.filesDir, "douyin-sdk-cache")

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
        cookieMap.putIfAbsent("bd_ticket_guard_client_data", clientDataCookie)
        cookieMap.putIfAbsent("bd_ticket_guard_client_web_domain", "2")

        // Ensure msToken exists (anonymous bootstrap cookie for bdms)
        if (cookieMap["msToken"].isNullOrBlank()) {
            initializeAnonymousToken(cookieMap, session.userAgent)
        }

        // Step 1: Refresh server_cert (and capture any refreshed ticket_guard server data)
        var currentProtect = session.protect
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
            onTicketCaptured = { currentProtect = it },
        )
        val newServerCert = certResponse.optString("server_cert", "").ifBlank { session.serverCert }
        if (newServerCert.isBlank()) {
            throw ImApiException("无法获取私信签名证书，请重新登录抖音", halt = true, failureCode = "cert_missing")
        }
        // Verify server cert is valid EC public key
        TicketSigner.parseEcPublicKey(newServerCert)

        val updatedSession = session.copy(
            protect = currentProtect,
            serverCert = newServerCert,
            cookies = cookieMap.entries.map { DouyinCookie(it.key, it.value) },
        )

        // Step 2: Prepare pinned SDK assets & compute `a_bogus` in an offline sandboxed WebView
        prepareSdkAssets(session.userAgent)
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
            now = Instant.now(),
        )
        val unsignedUrl = buildUrl(IDENTITY_PATH, sig.query)
        val anonymousCookies = cookieMap.filterKeys { it in ANONYMOUS_COOKIE_NAMES }
        val signedUrl = signUrlInOffscreenWebView(
            url = unsignedUrl,
            method = "GET",
            body = "",
            anonymousCookies = anonymousCookies,
            userAgent = session.userAgent,
        )

        // Step 3: Call get_identity_security_token with both `a_bogus` and `ticket_headers`
        val tokenData = requestPassport(
            method = "GET",
            path = IDENTITY_PATH,
            fields = identityFields,
            cookieMap = cookieMap,
            userAgent = session.userAgent,
            signingSession = updatedSession,
            signedUrlOverride = signedUrl,
            precomputedAidHeader = sig.headers["x-tt-passport-aid-sign"],
            acceptTicket = false,
            expectedPublicB64 = publicB64,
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

    private suspend fun initializeAnonymousToken(cookieMap: MutableMap<String, String>, userAgent: String) =
        withContext(Dispatchers.IO) {
            val req = Request.Builder()
                .url("$DOUYIN_ORIGIN/chat/")
                .header("User-Agent", userAgent)
                .get()
                .build()
            try {
                httpClient.newCall(req).execute().use { resp ->
                    captureSetCookies(resp.headers("Set-Cookie"), cookieMap)
                }
            } catch (_: Exception) {
                // Non-fatal: bdms can still run with existing cookies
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
        method: String,
        body: String,
        anonymousCookies: Map<String, String>,
        userAgent: String,
    ): String {
        val webmssdkJs = withContext(Dispatchers.IO) { File(sdkDir, PINNED_SDK_ASSETS[0].fileName).readText(Charsets.UTF_8) }
        val bdmsJs = withContext(Dispatchers.IO) { File(sdkDir, PINNED_SDK_ASSETS[1].fileName).readText(Charsets.UTF_8) }
        val cookieJson = JSONObject(anonymousCookies).toString()
        val inputJson = JSONObject().apply {
            put("url", url)
            put("method", method)
            put("body", body)
        }.toString()

        val resultDeferred = CompletableDeferred<String>()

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
                    fun onSigned(signedUrl: String) {
                        if (!resultDeferred.isCompleted) {
                            resultDeferred.complete(signedUrl)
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

        val signed = resultDeferred.await()
        val parsed = signed.toHttpUrl()
        if (parsed.scheme != "https" || parsed.host != "www.douyin.com" ||
            parsed.encodedPath != IDENTITY_PATH || parsed.queryParameter("a_bogus").isNullOrBlank()
        ) {
            throw ImApiException("安全签名结果校验未通过", halt = true, failureCode = "sdk_sign_invalid")
        }
        return signed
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
                var cookies = $cookieJson;
                for (var k in cookies) {
                  if (Object.prototype.hasOwnProperty.call(cookies, k)) {
                    document.cookie = k + '=' + cookies[k] + '; path=/';
                  }
                }
                window.__sparkSigned = null;
                var origFetch = window.fetch;
                window.fetch = function(resource, options) {
                  try {
                    var rawUrl = (typeof resource === 'string') ? resource : (resource && resource.url ? resource.url : '');
                    var abs = new URL(rawUrl, 'https://www.douyin.com/chat/');
                    if (abs.pathname === '$IDENTITY_PATH' && abs.searchParams.get('a_bogus')) {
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
                        window.SparkSignerBridge.onSigned(window.__sparkSigned);
                      } else {
                        window.SparkSignerBridge.onError('no_a_bogus');
                      }
                    });
                  } catch (e) {
                    window.SparkSignerBridge.onError('invoke:' + e);
                  }
                }, 120);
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
        onTicketCaptured: (TicketProtect) -> Unit,
    ): JSONObject = withContext(Dispatchers.IO) {
        val (url, aidSign) = if (signedUrlOverride != null && precomputedAidHeader != null) {
            signedUrlOverride to precomputedAidHeader
        } else {
            val sig = TicketSigner.requestSignature(
                path = path,
                params = if (method == "GET") BASE_PASSPORT_PARAMS + fields else BASE_PASSPORT_PARAMS,
                body = if (method == "POST") fields else null,
                now = Instant.now(),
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
            for ((k, v) in TicketSigner.ticketHeaders(signingSession, path)) {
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
                val msg = if (errCode == 2046) {
                    "抖音触发二次安全验证（2046），请在登录页重新验证"
                } else {
                    "认证刷新被拒绝（错误码 $errCode），请重新登录"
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
