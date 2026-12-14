package com.sparkkeeper.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.sparkkeeper.android.douyin.DouyinSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts the Douyin session at rest using an Android Keystore AES-256-GCM key.
 * Credentials are never stored in plaintext or backed up to cloud storage.
 */
class LocalSecretStore(private val context: Context) {
    private val sessionFile: File
        get() = File(context.filesDir, "douyin_session.enc")

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    suspend fun saveSession(session: DouyinSession) = withContext(Dispatchers.IO) {
        val plaintext = session.toJsonString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        val payload = ByteArray(1 + iv.size + ciphertext.size)
        payload[0] = iv.size.toByte()
        System.arraycopy(iv, 0, payload, 1, iv.size)
        System.arraycopy(ciphertext, 0, payload, 1 + iv.size, ciphertext.size)

        val tmp = File(context.filesDir, "douyin_session.enc.tmp.${random.nextInt(1_000_000)}")
        try {
            tmp.writeBytes(payload)
            if (!tmp.renameTo(sessionFile)) {
                sessionFile.writeBytes(payload)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    suspend fun loadSession(): DouyinSession? = withContext(Dispatchers.IO) {
        val file = sessionFile
        if (!file.isFile) return@withContext null
        try {
            val payload = file.readBytes()
            if (payload.size < 14) return@withContext null
            val ivLen = payload[0].toInt() and 0xFF
            if (ivLen < 12 || payload.size <= 1 + ivLen) return@withContext null
            val iv = payload.copyOfRange(1, 1 + ivLen)
            val ciphertext = payload.copyOfRange(1 + ivLen, payload.size)

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            val plaintext = cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
            DouyinSession.fromJsonString(plaintext)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun clearSession() = withContext(Dispatchers.IO) {
        if (sessionFile.exists()) {
            sessionFile.delete()
        }
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "spark_keeper_session_aes256_gcm"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private val random = SecureRandom()
    }
}
