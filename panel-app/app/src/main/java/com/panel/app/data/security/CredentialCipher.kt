package com.panel.app.data.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 面板凭据（密码 / token）的落盘加解密。
 *
 * 使用 AndroidKeyStore 中的 AES-GCM 密钥，密钥不出安全硬件/系统密钥库，
 * 不随应用备份或换机迁移。数据格式：`enc1:` + Base64(iv + ciphertext)。
 *
 * 兼容策略：
 *  - 没有前缀的字符串视为历史明文，原样返回；
 *  - 非密文的历史字符串仍可读取，便于迁移；
 *  - 加解密失败必须显式失败，不能悄悄将明文/密文当作成功结果。
 */
object CredentialCipher {

    private const val ALIAS = "panel_hub_cred_v1"
    private const val PREFIX = "enc1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128

    fun isEncrypted(value: String?): Boolean = value?.startsWith(PREFIX) == true

    fun isCiphertext(value: String?): Boolean = isEncrypted(value)

    fun encrypt(plain: String?): String? {
        if (plain.isNullOrEmpty() || isEncrypted(plain)) return plain
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            PREFIX + Base64.encodeToString(cipher.iv + body, Base64.NO_WRAP)
        }.getOrElse { throw IllegalStateException("无法安全加密凭据，未保存明文", it) }
    }

    fun decrypt(stored: String?): String? {
        if (stored.isNullOrEmpty() || !isEncrypted(stored)) return stored
        return runCatching {
            val bytes = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            require(bytes.size > IV_LENGTH)
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val key = (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
                ?: throw IllegalStateException("凭据加密密钥不存在")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                key,
                GCMParameterSpec(TAG_LENGTH_BITS, bytes, 0, IV_LENGTH)
            )
            String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH), Charsets.UTF_8)
        }.getOrElse { throw IllegalStateException("凭据无法解密，请重新登录或从备份恢复", it) }
    }

    /** UI compatibility accessor: keep rows available but never pass ciphertext as a usable secret. */
    fun decryptOrNull(stored: String?): String? = try {
        decrypt(stored)
    } catch (_: Exception) {
        null
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }
}
