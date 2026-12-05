package com.panel.app.data.security

import android.util.Base64
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * 备份文件密码加密（PBKDF2 + AES-GCM）。
 *
 * 格式（JSON 信封）：
 * {
 *   "format": "panel-hub-backup-encrypted",
 *   "version": 1,
 *   "iterations": 120000,
 *   "salt": "...",
 *   "iv": "...",
 *   "data": "..."
 * }
 *
 * 密码不落盘；每次导出使用随机 salt 与 IV。
 * 未加密的旧备份仍按原 JSON 解析，保持向后兼容。
 */
object BackupCipher {

    private const val FORMAT = "panel-hub-backup-encrypted"
    private const val VERSION = 1
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun isEncrypted(text: String): Boolean = runCatching {
        JsonParser.parseString(text).asJsonObject
            .get("format")?.asString == FORMAT
    }.getOrDefault(false)

    fun encrypt(plain: String, password: String): String {
        require(password.isNotEmpty()) { "密码不能为空" }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt, ITERATIONS),
            GCMParameterSpec(TAG_BITS, iv)
        )
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("version", VERSION)
            addProperty("iterations", ITERATIONS)
            addProperty("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            addProperty("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            addProperty("data", Base64.encodeToString(encrypted, Base64.NO_WRAP))
        }.toString()
    }

    fun decrypt(envelope: String, password: String): Result<String> = try {
        val root = JsonParser.parseString(envelope).asJsonObject
        require(root.get("format")?.asString == FORMAT) { "不是加密备份文件" }
        val iterations = (root.get("iterations")?.asInt ?: ITERATIONS)
            .coerceIn(10_000, 300_000)
        val salt = Base64.decode(
            root.get("salt")?.asString ?: error("缺少 salt"),
            Base64.NO_WRAP
        )
        val iv = Base64.decode(
            root.get("iv")?.asString ?: error("缺少 iv"),
            Base64.NO_WRAP
        )
        val data = Base64.decode(
            root.get("data")?.asString ?: error("缺少 data"),
            Base64.NO_WRAP
        )
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            deriveKey(password, salt, iterations),
            GCMParameterSpec(TAG_BITS, iv)
        )
        Result.success(String(cipher.doFinal(data), Charsets.UTF_8))
    } catch (e: Exception) {
        // GCM 认证失败（密码错误）与文件损坏在这里统一成用户可理解的提示
        Result.failure(IllegalArgumentException("密码错误或备份文件已损坏", e))
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        return try {
            val encoded = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
            SecretKeySpec(encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
