package com.screenask.data.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 基于 Android Keystore（AES-256-GCM）的本地 API Key 加密工具：
 * 缓存 Keystore SecretKey 句柄与脱敏展示结果，避免 Compose 重组期间反复触发 KeyMint Binder IPC。
 * 明文密钥永不缓存在内存中。
 */
class CryptoKeyStore {
    @Volatile
    private var cachedSecretKey: SecretKey? = null

    /** 仅缓存密文 -> 脱敏展示字符串（如 "sk-a••••9f2z"），绝不缓存明文 Key */
    private val maskedDisplayCache = ConcurrentHashMap<String, String>()

    private fun getOrCreateSecretKey(): SecretKey {
        cachedSecretKey?.let { return it }
        return synchronized(this) {
            cachedSecretKey?.let { return@synchronized it }
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            val resolved = existing ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                .apply {
                    init(
                        KeyGenParameterSpec.Builder(
                            KEY_ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                        )
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .setKeySize(256)
                            .build()
                    )
                }
                .generateKey()
            cachedSecretKey = resolved
            resolved
        }
    }

    fun encrypt(plainText: String): String {
        if (plainText.isBlank()) return ""
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        }
        val encrypted = Base64.encodeToString(
            cipher.iv + cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8)),
            Base64.NO_WRAP
        )
        putMaskedCache(encrypted, maskKey(plainText))
        return encrypted
    }

    fun decrypt(encryptedBase64: String): String {
        if (encryptedBase64.isBlank()) return ""
        return runCatching {
            val raw = Base64.decode(encryptedBase64, Base64.NO_WRAP)
            if (raw.size <= GCM_IV_LENGTH) return ""
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(
                    Cipher.DECRYPT_MODE,
                    getOrCreateSecretKey(),
                    GCMParameterSpec(GCM_TAG_BITS, raw, 0, GCM_IV_LENGTH)
                )
            }
            String(cipher.doFinal(raw, GCM_IV_LENGTH, raw.size - GCM_IV_LENGTH), StandardCharsets.UTF_8)
        }.getOrDefault("")
    }

    /** 返回脱敏展示文本并缓存，避免供应商列表每次滚动/重组都重复走 Keystore 解密 */
    fun maskEncrypted(encryptedBase64: String): String {
        if (encryptedBase64.isBlank()) return maskKey("")
        maskedDisplayCache[encryptedBase64]?.let { return it }
        val masked = maskKey(decrypt(encryptedBase64))
        putMaskedCache(encryptedBase64, masked)
        return masked
    }

    fun clearDisplayCache() {
        maskedDisplayCache.clear()
    }

    private fun putMaskedCache(encryptedBase64: String, masked: String) {
        if (maskedDisplayCache.size >= MAX_MASK_CACHE_ENTRIES) {
            maskedDisplayCache.clear()
        }
        maskedDisplayCache[encryptedBase64] = masked
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "screenask_api_key_aes_gcm_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH = 12
        private const val GCM_TAG_BITS = 128
        private const val MAX_MASK_CACHE_ENTRIES = 64

        fun maskKey(plainKey: String): String = when (val t = plainKey.trim()) {
            "" -> "未填写（免 Key 或待配置）"
            else -> if (t.length <= 8) "••••••••" else "${t.take(4)}••••${t.takeLast(4)}"
        }
    }
}
