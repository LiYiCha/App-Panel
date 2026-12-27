package com.panel.app.data.cache

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * 远程脚本内容的磁盘缓存。
 *
 * 内存缓存重启即失效，大文件每次重新下载成本很高；这里把读到的脚本落到
 * cacheDir，下次打开先展示缓存，再在后台用服务端内容刷新。
 */
object ScriptDiskCache {

    private const val DIR_NAME = "script_cache"
    private const val MAX_BYTES = 64L * 1024 * 1024

    fun load(context: Context, path: String): String? {
        val file = fileFor(context, path) ?: return null
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { file.readText() }.getOrNull()
    }

    fun save(context: Context, path: String, content: String) {
        if (content.isEmpty()) return
        runCatching {
            val dir = File(context.cacheDir, DIR_NAME).apply { mkdirs() }
            val file = fileFor(context, path) ?: return
            file.writeText(content)
            cleanup(dir)
        }
    }

    fun invalidate(context: Context, path: String) {
        runCatching { fileFor(context, path)?.delete() }
    }

    private fun fileFor(context: Context, path: String): File? {
        if (path.isBlank()) return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(path.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(context.cacheDir, DIR_NAME), "$digest.txt")
    }

    /** 超过 64MB 时按最后修改时间淘汰最旧文件 */
    private fun cleanup(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_BYTES) return
        files.sortedBy { it.lastModified() }.forEach { file ->
            if (total <= MAX_BYTES) return@forEach
            total -= file.length()
            runCatching { file.delete() }
        }
    }
}
