package com.smart.proxy

import android.util.Log

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.RequiresApi
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM encryption for sensitive credentials
 * (Gemini API key & proxy password), with automatic transparent migration of legacy values.
 */
object SecretVault {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "smartproxy_aes_gcm_v1"
    private const val PREFIX_V1 = "enc:v1:"
    private const val PREFIX_LEGACY = "enc:v0:"
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        if (plainText.startsWith(PREFIX_V1) || plainText.startsWith(PREFIX_LEGACY)) return plainText

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val key = getOrCreateAesKey()
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
                val combined = ByteArray(iv.size + encrypted.size)
                System.arraycopy(iv, 0, combined, 0, iv.size)
                System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
                return PREFIX_V1 + Base64.encodeToString(combined, Base64.NO_WRAP)
            } catch (e: Exception) { Log.w("SmartProxy", "SecretVault: suppressed exception", e) }
        }
        return PREFIX_LEGACY + Base64.encodeToString(plainText.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    fun decrypt(storedValue: String): String {
        if (storedValue.isEmpty()) return ""
        if (storedValue.startsWith(PREFIX_V1)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                return try {
                    val raw = Base64.decode(storedValue.removePrefix(PREFIX_V1), Base64.NO_WRAP)
                    if (raw.size <= GCM_IV_LEN) return ""
                    val iv = raw.copyOfRange(0, GCM_IV_LEN)
                    val cipherBytes = raw.copyOfRange(GCM_IV_LEN, raw.size)
                    val key = getOrCreateAesKey()
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                    String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
                } catch (e: Exception) {
                        Log.w("SmartProxy", "SecretVault: suppressed exception", e)
                        ""
                    }
            }
            return ""
        }
        if (storedValue.startsWith(PREFIX_LEGACY)) {
            return try {
                String(Base64.decode(storedValue.removePrefix(PREFIX_LEGACY), Base64.NO_WRAP), Charsets.UTF_8)
            } catch (e: Exception) {
                    Log.w("SmartProxy", "SecretVault: suppressed exception", e)
                    ""
                }
        }
        // Legacy plain-text value from v1.9.0 or older
        return storedValue
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @Synchronized
    private fun getOrCreateAesKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }
}
