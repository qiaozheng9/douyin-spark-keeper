package com.sparkkeeper.android.douyin

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure JCA implementation of Douyin's session-bound ticket guard signature
 * and passport daily request signature. Zero third-party crypto dependencies.
 * Ported from backend/douyin/im_sign.py and backend/douyin/native_login_probe.py.
 */
object TicketSigner {
    // Public app identifier from Douyin's web frontend (not a user credential).
    private const val WEB_APP_KEY = "163e7ce78d58971a41f5b969996d85c2"

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray = ByteArray(0), info: ByteArray = ByteArray(0), length: Int = 32): ByteArray {
        val actualSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(actualSalt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val toCopy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, toCopy)
            offset += toCopy
            counter++
        }
        return out
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun secp256r1Spec(): ECParameterSpec {
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        return params.getParameterSpec(ECParameterSpec::class.java)
    }

    fun parseEcPrivateKeyPem(pem: String): ECPrivateKey {
        val cleaned = pem
            .replace("-----BEGIN PRIVATE KEY-----", "")
            .replace("-----END PRIVATE KEY-----", "")
            .replace("-----BEGIN EC PRIVATE KEY-----", "")
            .replace("-----END EC PRIVATE KEY-----", "")
            .replace("\\s".toRegex(), "")
        val der = Base64.getDecoder().decode(cleaned)
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
        return key as? ECPrivateKey ?: throw IllegalArgumentException("EC private key required")
    }

    /**
     * Derive uncompressed X9.62 public point (65 bytes: 0x04 || X(32) || Y(32))
     * from a P-256 private key via standard scalar multiplication on secp256r1.
     */
    fun publicPointUncompressed(privateKey: ECPrivateKey): ByteArray {
        val spec = privateKey.params ?: secp256r1Spec()
        val point = scalarMultiply(spec.generator, privateKey.s, spec.curve.field.fieldSize, spec)
        val out = ByteArray(65)
        out[0] = 0x04
        writeFixed32(point.affineX, out, 1)
        writeFixed32(point.affineY, out, 33)
        return out
    }

    fun parseEcPublicKey(certOrPub: String): ECPublicKey {
        if (certOrPub.startsWith("pub.")) {
            val raw = Base64.getDecoder().decode(certOrPub.removePrefix("pub.").trim())
            if (raw.size != 65 || raw[0] != 0x04.toByte()) {
                throw IllegalArgumentException("Unsupported uncompressed EC public key")
            }
            val x = BigInteger(1, raw.copyOfRange(1, 33))
            val y = BigInteger(1, raw.copyOfRange(33, 65))
            val pubSpec = ECPublicKeySpec(ECPoint(x, y), secp256r1Spec())
            return KeyFactory.getInstance("EC").generatePublic(pubSpec) as ECPublicKey
        }
        val factory = CertificateFactory.getInstance("X.509")
        val cert = factory.generateCertificate(ByteArrayInputStream(certOrPub.toByteArray(Charsets.UTF_8)))
        return cert.publicKey as? ECPublicKey ?: throw IllegalArgumentException("Certificate is not EC key")
    }

    fun ticketHeaders(
        session: DouyinSession,
        path: String,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
    ): Map<String, String> {
        session.requireSendKeys()
        return try {
            val privateKey = parseEcPrivateKeyPem(session.privateKeyPem)
            val publicB64 = Base64.getEncoder().encodeToString(publicPointUncompressed(privateKey))
            val content = "ticket=${session.protect.ticket}&path=$path&timestamp=$timestampSec"
                .toByteArray(Charsets.UTF_8)

            val (signatureBytes, signType) = if (session.protect.clientCert.startsWith("pub.")) {
                if (session.serverCert.isBlank()) {
                    throw IllegalArgumentException("Missing server certificate for ECDH")
                }
                val serverKey = parseEcPublicKey(session.serverCert)
                val agreement = KeyAgreement.getInstance("ECDH")
                agreement.init(privateKey)
                agreement.doPhase(serverKey, true)
                val shared = agreement.generateSecret()
                val secret = hkdfSha256(ikm = shared, salt = ByteArray(0), info = ByteArray(0), length = 32)
                hmacSha256(secret, content) to "1"
            } else {
                val signer = Signature.getInstance("SHA256withECDSA")
                signer.initSign(privateKey)
                signer.update(content)
                signer.sign() to "0"
            }

            val payload = JSONObject().apply {
                put("ts_sign", session.protect.tsSign)
                put("req_content", "ticket,path,timestamp")
                put("req_sign", Base64.getEncoder().encodeToString(signatureBytes))
                put("timestamp", timestampSec)
                if (session.cookieValue("_bd_ticket_crypt_cookie").isNotBlank()) {
                    put("t_trust", 1)
                }
            }
            val clientDataB64 = Base64.getEncoder().encodeToString(payload.toString().toByteArray(Charsets.UTF_8))
            mapOf(
                "bd-ticket-guard-client-data" to clientDataB64,
                "bd-ticket-guard-ree-public-key" to publicB64,
                "bd-ticket-guard-version" to "2",
                "bd-ticket-guard-web-version" to if (session.protect.tsSign.startsWith("ts.1")) "1" else "2",
                "bd-ticket-guard-web-sign-type" to signType,
            )
        } catch (e: NotLoggedInException) {
            throw e
        } catch (_: Exception) {
            throw NotLoggedInException("接口签名凭据无法使用，请重新登录抖音")
        }
    }

    data class PassportSignature(
        val query: Map<String, String>,
        val headers: Map<String, String>,
    )

    fun requestSignature(
        path: String,
        params: Map<String, String>,
        body: Map<String, String>? = null,
        now: Instant = Instant.now(),
    ): PassportSignature {
        val utcDate = now.atOffset(ZoneOffset.UTC).toLocalDate()
        val noonSec = utcDate.atTime(12, 0, 0).toEpochSecond(ZoneOffset.UTC)
        val timestamp = noonSec.toString()

        val query = LinkedHashMap<String, String>()
        query["ts"] = timestamp
        query.putAll(params)

        val payload = body.orEmpty()
        val key = hkdfSha256(
            ikm = WEB_APP_KEY.toByteArray(Charsets.UTF_8),
            salt = timestamp.toByteArray(Charsets.UTF_8),
            info = ByteArray(0),
            length = 32,
        )
        val aidSignBytes = hmacSha256(key, "aid=6383&path=$path&ts=$timestamp".toByteArray(Charsets.UTF_8))
        val aidSign = aidSignBytes.joinToString("") { "%02x".format(it) }

        val sortedKeys = query.keys.sorted().take(10)
        val queryString = sortedKeys.joinToString("&") { k -> "$k=${query[k]}" }
        val bodyString = payload.keys.sorted().joinToString("&") { k -> "$k=${payload[k]}" }
        val sign = sha256Hex("$queryString&$bodyString&app_key=$WEB_APP_KEY".toByteArray(Charsets.UTF_8))
        val qs = sortedKeys.joinToString(",").toByteArray(Charsets.UTF_8)
            .joinToString("") { b -> Integer.toHexString((b.toInt() and 0xFF) xor 5) }

        val finalQuery = LinkedHashMap(query)
        finalQuery["sign"] = sign
        finalQuery["qs"] = qs
        return PassportSignature(
            query = finalQuery,
            headers = mapOf("x-tt-passport-aid-sign" to aidSign),
        )
    }

    private fun writeFixed32(value: BigInteger, dest: ByteArray, offset: Int) {
        val raw = value.toByteArray()
        val srcStart = if (raw.size > 32) raw.size - 32 else 0
        val copyLen = minOf(raw.size, 32)
        val destStart = offset + (32 - copyLen)
        System.arraycopy(raw, srcStart, dest, destStart, copyLen)
    }

    // Minimal affine-point scalar multiplication on prime curve y^2 = x^3 + a*x + b (mod p)
    private fun scalarMultiply(g: ECPoint, k: BigInteger, @Suppress("UNUSED_PARAMETER") bitSize: Int, spec: ECParameterSpec): ECPoint {
        val field = spec.curve.field as java.security.spec.ECFieldFp
        val p = field.p
        val a = spec.curve.a
        var result: ECPoint? = null
        var addend: ECPoint? = g
        var scalar = k.mod(spec.order)
        while (scalar.signum() > 0) {
            if (scalar.testBit(0)) {
                result = pointAdd(result, addend, p, a)
            }
            addend = pointDouble(addend, p, a)
            scalar = scalar.shiftRight(1)
        }
        return result ?: ECPoint.POINT_INFINITY
    }

    private fun pointAdd(p1: ECPoint?, p2: ECPoint?, p: BigInteger, a: BigInteger): ECPoint? {
        if (p1 == null || p1 == ECPoint.POINT_INFINITY) return p2
        if (p2 == null || p2 == ECPoint.POINT_INFINITY) return p1
        if (p1.affineX == p2.affineX) {
            return if ((p1.affineY + p2.affineY).mod(p) == BigInteger.ZERO) {
                ECPoint.POINT_INFINITY
            } else {
                pointDouble(p1, p, a)
            }
        }
        val dy = (p2.affineY - p1.affineY).mod(p)
        val dx = (p2.affineX - p1.affineX).mod(p)
        val lambda = dy.multiply(dx.modInverse(p)).mod(p)
        val x3 = (lambda.multiply(lambda) - p1.affineX - p2.affineX).mod(p)
        val y3 = (lambda.multiply(p1.affineX - x3) - p1.affineY).mod(p)
        return ECPoint(x3, y3)
    }

    private fun pointDouble(pt: ECPoint?, p: BigInteger, a: BigInteger): ECPoint? {
        if (pt == null || pt == ECPoint.POINT_INFINITY) return ECPoint.POINT_INFINITY
        val twoY = pt.affineY.shiftLeft(1).mod(p)
        if (twoY == BigInteger.ZERO) return ECPoint.POINT_INFINITY
        val num = BigInteger.valueOf(3).multiply(pt.affineX).multiply(pt.affineX).add(a).mod(p)
        val lambda = num.multiply(twoY.modInverse(p)).mod(p)
        val x3 = (lambda.multiply(lambda) - pt.affineX.shiftLeft(1)).mod(p)
        val y3 = (lambda.multiply(pt.affineX - x3) - pt.affineY).mod(p)
        return ECPoint(x3, y3)
    }
}
