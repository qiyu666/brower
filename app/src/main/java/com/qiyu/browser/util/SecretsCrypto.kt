package com.qiyu.browser.util

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 用 Android Keystore（安全硬件、密钥不可导出）里的 AES-GCM 密钥加密敏感字符串（如 AI apiKey），
 * 密文以 Base64 落盘；空串/旧明文 原样返回，便于迁移。
 */
object SecretsCrypto {
    private const val KEY_ALIAS = "qiyu_browser_secret"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val kg = KeyGenerator.getInstance("AES", "AndroidKeyStore")
        kg.init(spec)
        return kg.generateKey()
    }

    /** 加密；空串返回空串。 */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val iv = ByteArray(12)
            java.security.SecureRandom().nextBytes(iv)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv))
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(iv + ct, Base64.NO_WRAP)
        } catch (e: Exception) {
            plain  // 加密失败兜底（不应发生）
        }
    }

    /** 解密；空串返回空串，非密文（旧明文/损坏）原样返回以便向后兼容。 */
    fun decrypt(data: String): String {
        if (data.isEmpty()) return ""
        return try {
            val raw = Base64.decode(data, Base64.NO_WRAP)
            if (raw.size < 13) return data  // 太短，非 GCM 密文
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, 12))
            String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8)
        } catch (e: Exception) {
            data
        }
    }
}
