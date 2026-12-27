package com.panel.app.util

import com.panel.app.data.local.LocalRepoStore
import com.panel.app.data.local.LocalRepoSub
import com.panel.corescript.store.LocalWorkspaceStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile

/**
 * 本地拉库：把远程仓库（GitHub / Gitee 仓库页、zip 直链、raw 单文件）
 * 下载并写入本地工作区。仓库页会转成对应平台的 zip 归档地址。
 */
object LocalRepoFetcher {

    data class Report(val files: Int, val skipped: Int, val message: String)

    private const val MAX_BYTES = 5 * 1024 * 1024
    private const val MAX_ARCHIVE_BYTES = 50 * 1024 * 1024
    private const val MAX_EXTRACTED_BYTES = 100 * 1024 * 1024
    private const val MAX_ENTRIES = 2_000

    fun sync(sub: LocalRepoSub, workspace: LocalWorkspaceStore): Result<Report> = runCatching {
        val targetRoot = sub.target.ifBlank { LocalRepoStore.repoNameOf(sub.url) }
        val source = archiveUrl(sub.url, sub.branch)
        val temp = File.createTempFile("repo-sync", ".bin")
        try {
            download(source, temp, MAX_ARCHIVE_BYTES)
            if (isZip(source, temp)) {
                syncZip(sub, workspace, targetRoot, temp)
            } else {
                require(temp.length() <= MAX_BYTES) { "文件超过 5MB" }
                val name = sub.url.substringBefore('?').substringAfterLast('/')
                    .ifBlank { "script.txt" }
                val bytes = temp.readBytes()
                if (bytes.isEmpty()) error("下载内容为空")
                if (bytes.size > MAX_BYTES) error("文件超过 5MB")
                if (bytes.contains(0.toByte())) error("不支持二进制文件")
                val path = if (targetRoot.isBlank()) name else "$targetRoot/$name"
                workspace.createFile(path, bytes.toString(Charsets.UTF_8)).getOrThrow()
                Report(1, 0, "已同步 $path")
            }
        } finally {
            temp.delete()
        }
    }

    /** 仓库页地址转归档 zip 地址；zip 直链 / raw / codeload 等原样返回 */
    fun archiveUrl(url: String, branch: String): String {
        val clean = url.trim().removeSuffix("/")
        val ref = branch.ifBlank { "main" }
        val github = Regex("^https?://(?:www\\.)?github\\.com/([^/]+)/([^/]+?)(?:\\.git)?$")
            .find(clean)
        if (github != null) {
            val owner = github.groupValues[1]
            val repo = github.groupValues[2]
            return "https://codeload.github.com/$owner/$repo/zip/refs/heads/$ref"
        }
        val gitee = Regex("^https?://(?:www\\.)?gitee\\.com/([^/]+)/([^/]+?)(?:\\.git)?$")
            .find(clean)
        if (gitee != null) {
            val owner = gitee.groupValues[1]
            val repo = gitee.groupValues[2]
            return "https://gitee.com/$owner/$repo/repository/archive/$ref.zip"
        }
        return clean
    }

    private fun syncZip(
        sub: LocalRepoSub,
        workspace: LocalWorkspaceStore,
        targetRoot: String,
        file: File
    ): Report {
        val exts = sub.extensions.split(',', ';', ' ')
            .map { it.trim().lowercase().removePrefix(".") }
            .filter { it.isNotEmpty() }
        ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().toList()
            require(entries.size <= MAX_ENTRIES) { "压缩包文件数量超过限制" }
            val filesOnly = entries.filter { !it.isDirectory }
            val rootPrefix = commonRoot(filesOnly.map { it.name })
            var files = 0
            var skipped = 0
            var extractedBytes = 0L
            filesOnly.forEach { entry ->
                var rel = entry.name
                if (rootPrefix.isNotEmpty() && rel.startsWith(rootPrefix)) rel = rel.removePrefix(rootPrefix)
                rel = rel.trimStart('/')
                if (rel.isBlank() || rel.startsWith('/') || rel.split('/').any { it == ".." || it == "." }) return@forEach
                val ext = rel.substringAfterLast('.', "").lowercase()
                if (exts.isNotEmpty() && ext !in exts) {
                    skipped++
                    return@forEach
                }
                if (entry.size > MAX_BYTES) {
                    skipped++
                    return@forEach
                }
                val bytes = try {
                    zip.getInputStream(entry).use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            extractedBytes += n
                            require(total <= MAX_BYTES && extractedBytes <= MAX_EXTRACTED_BYTES) { "解压内容超过限制" }
                            out.write(buffer, 0, n)
                        }
                        out.toByteArray()
                    }
                } catch (e: IllegalArgumentException) {
                    if (e.message?.contains("超过限制") == true) throw e
                    skipped++
                    return@forEach
                } catch (_: Exception) {
                    skipped++
                    return@forEach
                }
                if (bytes.isEmpty() || bytes.contains(0.toByte())) {
                    skipped++
                    return@forEach
                }
                val path = if (targetRoot.isBlank()) rel else "$targetRoot/$rel"
                workspace.createFile(path, bytes.toString(Charsets.UTF_8)).getOrThrow()
                files++
            }
            return Report(files, skipped, "同步 $files 个文件" + if (skipped > 0) "，跳过 $skipped 个" else "")
        }
    }

    /** zip 内若所有文件共享同一个顶级目录（GitHub 归档的 repo-main/），同步时去掉 */
    private fun commonRoot(names: List<String>): String {
        if (names.isEmpty()) return ""
        val segs = names.map { it.substringBefore('/') }
        val root = segs.first()
        val shared = segs.all { it == root } && names.all { it.contains('/') }
        return if (shared) "$root/" else ""
    }

    private fun isZip(source: String, file: File): Boolean {
        if (source.endsWith(".zip", ignoreCase = true) || source.contains("/zip/")) return true
        return runCatching {
            file.inputStream().use { input ->
                val head = ByteArray(2)
                input.read(head) == 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
            }
        }.getOrDefault(false)
    }

    private fun download(url: String, target: File, maxBytes: Int) {
        var current = URL(url)
        var redirects = 0
        while (true) {
            require(current.protocol.equals("https", ignoreCase = true)) { "只允许 HTTPS 下载地址" }
            val conn = current.openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 60_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "PanelApp")
            try {
            conn.connect()
            val code = conn.responseCode
            if (code in 300..399) {
                require(redirects < 5) { "重定向次数超过限制" }
                val location = conn.getHeaderField("Location") ?: error("HTTP $code 缺少跳转地址")
                current = URL(current, location)
                require(current.protocol.equals("https", ignoreCase = true)) { "拒绝跳转到非 HTTPS 地址" }
                redirects++
                conn.disconnect()
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                error("HTTP $code")
            }
            val declared = conn.getHeaderFieldLong("Content-Length", -1L)
            require(declared <= 0L || declared <= maxBytes) { "下载内容超过限制" }
            conn.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= maxBytes) { "下载内容超过限制" }
                        output.write(buffer, 0, n)
                    }
                }
            }
            conn.disconnect()
            return
            } finally {
                conn.disconnect()
            }
        }
    }
}
