package com.panel.app.data.local

import android.content.Context
import com.panel.app.data.security.CredentialCipher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** 本地环境变量；secret=true 时值以 AndroidKeyStore AES-GCM 加密落盘 */
data class LocalEnvEntry(
    val id: String,
    val name: String,
    val value: String,
    val remarks: String = "",
    val enabled: Boolean = true,
    val secret: Boolean = false,
    val pinned: Boolean = false
)

/**
 * 本地变量持久化：filesDir/local_envs.json（临时文件 + 原子替换）。
 * 与面板环境变量完全独立，仅在本地任务运行时注入。
 */
class LocalEnvStore(context: Context) {

    private val file = File(context.applicationContext.filesDir, "local_envs.json")
    private val lock = Any()

    fun list(): List<LocalEnvEntry> = synchronized(lock) { readLocked() }

    fun get(id: String): LocalEnvEntry? = list().firstOrNull { it.id == id }

    fun save(entry: LocalEnvEntry): LocalEnvEntry = synchronized(lock) {
        val normalized = if (entry.id.isBlank()) entry.copy(id = UUID.randomUUID().toString()) else entry
        val current = readLocked()
        // 已存在则原位替换，避免编辑/启停后变量被追加到末尾打乱拖拽排序
        val updated = if (current.any { it.id == normalized.id }) {
            current.map { if (it.id == normalized.id) normalized else it }
        } else {
            current + normalized
        }
        writeLocked(updated)
        normalized
    }

    fun delete(id: String) = synchronized(lock) {
        writeLocked(readLocked().filterNot { it.id == id })
    }

    /** 运行注入：仅启用且名称合法的变量 */
    fun enabledMap(): Map<String, String> = list()
        .filter { it.enabled && it.name.isNotBlank() }
        .associate { it.name.trim() to it.value }

    fun replaceAll(entries: List<LocalEnvEntry>) = synchronized(lock) {
        writeLocked(entries)
    }

    private fun readLocked(): List<LocalEnvEntry> {
        if (!file.isFile) return emptyList()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("envs") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id", "").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = obj.optString("name", "")
            val secret = obj.optBoolean("secret", false)
            val stored = obj.optString("value", "")
            LocalEnvEntry(
                id = id,
                name = name,
                value = if (secret) CredentialCipher.decryptOrNull(stored) ?: "" else stored,
                remarks = obj.optString("remarks", ""),
                enabled = obj.optBoolean("enabled", true),
                secret = secret,
                pinned = obj.optBoolean("pinned", false)
            )
        }
    }

    private fun writeLocked(entries: List<LocalEnvEntry>) {
        val arr = JSONArray()
        entries.forEach { entry ->
            val stored = if (entry.secret) requireNotNull(CredentialCipher.encrypt(entry.value)) else entry.value
            arr.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("name", entry.name)
                    .put("value", stored)
                    .put("remarks", entry.remarks)
                    .put("enabled", entry.enabled)
                    .put("secret", entry.secret)
                    .put("pinned", entry.pinned)
            )
        }
        val root = JSONObject().put("version", 1).put("envs", arr)
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(root.toString())
            tmp.delete()
        }
    }
}
