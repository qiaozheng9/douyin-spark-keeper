package com.sparkkeeper.android.douyin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64

class TicketSignerTest {
    private fun generateP256PemPair(): Pair<String, String> {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val kp = gen.generateKeyPair()
        val privPem = "-----BEGIN PRIVATE KEY-----\n" +
            Base64.getEncoder().encodeToString(kp.private.encoded) +
            "\n-----END PRIVATE KEY-----"
        val pubPoint = TicketSigner.publicPointUncompressed(kp.private as ECPrivateKey)
        val pubString = "pub." + Base64.getEncoder().encodeToString(pubPoint)
        return privPem to pubString
    }

    @Test
    fun computesTicketHeadersWithEcdhHmacSignType1() {
        val (clientPrivPem, clientPub) = generateP256PemPair()
        val (_, serverPub) = generateP256PemPair()

        val session = DouyinSession(
            uid = "10086",
            nickname = "tester",
            cookies = listOf(
                DouyinCookie("sessionid", "abc123"),
                DouyinCookie("_bd_ticket_crypt_cookie", "trust_me"),
            ),
            protect = TicketProtect(
                ticket = "hash.testticket",
                tsSign = "ts.2.sample",
                clientCert = clientPub,
            ),
            privateKeyPem = clientPrivPem,
            serverCert = serverPub,
        )

        val headers = TicketSigner.ticketHeaders(session, "/v1/message/send", timestampSec = 1750000000L)
        assertEquals("2", headers["bd-ticket-guard-version"])
        assertEquals("2", headers["bd-ticket-guard-web-version"])
        assertEquals("1", headers["bd-ticket-guard-web-sign-type"])
        assertEquals(clientPub.removePrefix("pub."), headers["bd-ticket-guard-ree-public-key"])

        val clientDataJson = String(Base64.getDecoder().decode(headers["bd-ticket-guard-client-data"]!!))
        val obj = JSONObject(clientDataJson)
        assertEquals("ts.2.sample", obj.getString("ts_sign"))
        assertEquals("ticket,path,timestamp", obj.getString("req_content"))
        assertEquals(1750000000L, obj.getLong("timestamp"))
        assertEquals(1, obj.getInt("t_trust"))
        assertTrue(obj.getString("req_sign").isNotBlank())
    }

    @Test
    fun computesPassportRequestSignatureDeterministically() {
        val fixedTime = Instant.parse("2026-06-15T08:30:00Z")
        val sig = TicketSigner.requestSignature(
            path = "/passport/safe/get_identity_security_token/",
            params = mapOf("aid" to "6383", "scene" to "web_im"),
            body = null,
            now = fixedTime,
        )
        // 2026-06-15T12:00:00Z -> 1781524800
        assertEquals("1781524800", sig.query["ts"])
        assertNotNull(sig.query["sign"])
        assertEquals(64, sig.query["sign"]!!.length)
        assertNotNull(sig.query["qs"])
        assertTrue(sig.headers["x-tt-passport-aid-sign"]!!.length == 64)
    }

    @Test
    fun derivedPublicPointMatchesKeyPairPublicKey() {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"))
        val kp = gen.generateKeyPair()
        val derived = TicketSigner.publicPointUncompressed(kp.private as ECPrivateKey)
        val parsed = TicketSigner.parseEcPublicKey("pub." + Base64.getEncoder().encodeToString(derived))
        val expected = kp.public as ECPublicKey
        assertEquals(expected.w.affineX, parsed.w.affineX)
        assertEquals(expected.w.affineY, parsed.w.affineY)
    }
}
