package com.sparkkeeper.android.douyin

import org.json.JSONObject

/**
 * Extracts Douyin IM credentials from WebView CookieManager strings and localStorage JSON.
 * Pure Kotlin (no Android framework dependency) so it can be thoroughly unit-tested on JVM.
 */
object WebViewCredentialExtractor {

    /**
     * JavaScript snippet evaluated inside the logged-in Douyin WebView (origin https://www.douyin.com)
     * to read only the required IM signing keys and user display info from localStorage.
     */
    val LOCAL_STORAGE_EXTRACT_JS: String = """
        (function() {
          try {
            var read = function(k) { return window.localStorage ? window.localStorage.getItem(k) : null; };
            return JSON.stringify({
              user_info: read('user_info') || '',
              web_protect: read('security-sdk/s_sdk_sign_data_key/web_protect') || '',
              crypt_sdk: read('security-sdk/s_sdk_crypt_sdk') || '',
              server_cert: read('security-sdk/s_sdk_server_cert_key') || ''
            });
          } catch (e) {
            return JSON.stringify({ error: String(e) });
          }
        })();
    """.trimIndent()

    fun parseCookieHeader(rawHeader: String?, domain: String = ".douyin.com"): List<DouyinCookie> {
        if (rawHeader.isNullOrBlank()) return emptyList()
        val result = ArrayList<DouyinCookie>()
        for (part in rawHeader.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val name = trimmed.substring(0, eq).trim()
            val value = trimmed.substring(eq + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                result.add(DouyinCookie(name = name, value = value, domain = domain))
            }
        }
        return result
    }

    fun mergeCookies(vararg lists: List<DouyinCookie>): List<DouyinCookie> {
        val merged = LinkedHashMap<String, DouyinCookie>()
        for (list in lists) {
            for (cookie in list) {
                if (cookie.name.isNotBlank() && cookie.value.isNotBlank()) {
                    merged[cookie.name] = cookie
                }
            }
        }
        return merged.values.toList()
    }

    /**
     * Mirrors backend/douyin/im_session.py `unwrap()` to handle multi-encoded JSON strings
     * and `{"data": ...}` wrappers used by ByteDance security-sdk localStorage entries.
     */
    fun unwrapJsonObject(raw: Any?): JSONObject? {
        var current: Any? = raw
        repeat(5) {
            when (current) {
                is String -> {
                    val trimmed = current.trim()
                    if (trimmed.isEmpty()) return null
                    current = try {
                        if (trimmed.startsWith("{")) {
                            JSONObject(trimmed)
                        } else if (trimmed.startsWith("\"")) {
                            // Unquote a JSON-encoded string
                            JSONObject("{\"v\":$trimmed}").get("v")
                        } else {
                            return null
                        }
                    } catch (_: Exception) {
                        return null
                    }
                }
                is JSONObject -> {
                    if (current.length() == 1 && current.has("data")) {
                        current = current.opt("data")
                    } else {
                        return current
                    }
                }
                else -> return null
            }
        }
        return current as? JSONObject
    }

    data class ExtractionState(
        val hasSessionCookie: Boolean,
        val hasSigningKeys: Boolean,
        val session: DouyinSession?,
    )

    fun extract(
        cookies: List<DouyinCookie>,
        localStoragePayloadJson: String,
        userAgent: String = DEFAULT_DESKTOP_UA,
    ): ExtractionState {
        val hasSessionCookie = cookies.any { it.name in SESSION_COOKIE_NAMES && it.value.isNotBlank() }
        val payloadObj = unwrapJsonObject(localStoragePayloadJson)
            ?: return ExtractionState(hasSessionCookie, false, null)

        val userObj = unwrapJsonObject(payloadObj.opt("user_info"))
        val protectObj = unwrapJsonObject(payloadObj.opt("web_protect"))
        val cryptObj = unwrapJsonObject(payloadObj.opt("crypt_sdk"))
        val serverObj = unwrapJsonObject(payloadObj.opt("server_cert"))

        val protect = TicketProtect(
            ticket = protectObj?.optString("ticket", "").orEmpty(),
            tsSign = protectObj?.optString("ts_sign", "").orEmpty(),
            clientCert = protectObj?.optString("client_cert", "").orEmpty(),
        )
        val privateKeyPem = cryptObj?.optString("ec_privateKey", "").orEmpty()
        val serverCert = serverObj?.optString("cert", "").orEmpty()

        val rawUid = userObj?.optString("uid", "").orEmpty()
        val uid = if (rawUid.isNotEmpty() && rawUid.all { it.isDigit() }) rawUid else ""
        val nickname = userObj?.optString("nickname", "").orEmpty().trim()

        val hasSigningKeys = privateKeyPem.isNotBlank() && protect.isComplete
        if (!hasSessionCookie || !hasSigningKeys) {
            return ExtractionState(hasSessionCookie, hasSigningKeys, null)
        }

        val session = DouyinSession(
            uid = uid,
            nickname = nickname,
            cookies = cookies,
            protect = protect,
            privateKeyPem = privateKeyPem,
            serverCert = serverCert,
            userAgent = userAgent,
        )
        return ExtractionState(
            hasSessionCookie = true,
            hasSigningKeys = true,
            session = session,
        )
    }
}
