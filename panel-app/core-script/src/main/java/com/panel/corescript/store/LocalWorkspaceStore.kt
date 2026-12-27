package com.panel.corescript.store

import com.panel.corescript.engine.ScriptLang
import java.io.File

/** 工作区中的一个文件或目录 */
data class WorkspaceFile(
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long,
    val lang: ScriptLang?
)

/** 工作区树节点：relativePath 为相对工作区根的路径，depth 根级为 0 */
data class WorkspaceNode(
    val relativePath: String,
    val name: String,
    val depth: Int,
    val isDirectory: Boolean,
    val children: List<WorkspaceNode> = emptyList(),
    val file: WorkspaceFile? = null
)

/**
 * 真实目录工作区：
 * - 顶层目录 = 项目；根级文件 = 独立文件；
 * - 相对路径为唯一标识；
 * - 所有路径校验后必须落在 baseDir 内；
 * - 跳过隐藏文件、.git、node_modules、__pycache__ 等目录。
 */
class LocalWorkspaceStore(private val baseDir: File) {

    init {
        baseDir.mkdirs()
    }

    fun baseDirPath(): String = baseDir.absolutePath

    /** 校验并解析相对路径；空路径返回 baseDir 本身（仅目录场景使用） */
    fun fileFor(relativePath: String): File {
        val normalized = normalize(relativePath)
            ?: throw IllegalArgumentException("路径不合法")
        val canonicalBase = baseDir.canonicalFile
        val target = if (normalized.isEmpty()) canonicalBase else File(baseDir, normalized).canonicalFile
        require(
            target.path == canonicalBase.path ||
                target.path.startsWith(canonicalBase.path + File.separator)
        ) { "路径越界" }
        return target
    }

    fun exists(relativePath: String): Boolean =
        runCatching { fileFor(relativePath).exists() }.getOrDefault(false)

    fun isRunnable(relativePath: String): Boolean =
        ScriptLang.fromFileName(relativePath.substringAfterLast('/')) != null

    /** 全部文件（不含目录），按相对路径排序 */
    fun listFiles(): List<WorkspaceFile> {
        val result = mutableListOf<WorkspaceFile>()
        walkFiles(baseDir, "", result)
        return result.sortedBy { it.relativePath }
    }

    /** 工作区树：目录在前、文件在后；目录可展开 */
    fun tree(): List<WorkspaceNode> = listDir(baseDir, "", 0)

    fun read(relativePath: String): Result<String> = runCatching {
        val file = fileFor(relativePath)
        require(file.isFile) { "文件不存在" }
        require(file.length() <= MAX_TEXT_BYTES) { "文件过大（上限 ${MAX_TEXT_BYTES / 1024 / 1024}MB）" }
        file.readText()
    }

    fun write(relativePath: String, content: String): Result<Unit> = runCatching {
        val file = fileFor(relativePath)
        require(file.isFile) { "文件不存在" }
        file.writeText(content)
    }

    fun createFile(relativePath: String, content: String = ""): Result<File> = runCatching {
        val file = fileFor(relativePath)
        require(relativePath.isNotBlank()) { "文件名不能为空" }
        require(!file.exists()) { "同名文件已存在" }
        file.parentFile?.mkdirs()
        file.writeText(content)
        file
    }

    fun createFolder(relativePath: String): Result<Unit> = runCatching {
        val dir = fileFor(relativePath)
        require(relativePath.isNotBlank()) { "目录名不能为空" }
        require(!dir.exists()) { "同名目录已存在" }
        require(dir.mkdirs()) { "创建目录失败" }
        Unit
    }

    fun deleteFile(relativePath: String): Result<Unit> = runCatching {
        val file = fileFor(relativePath)
        require(file.isFile) { "文件不存在" }
        require(file.delete()) { "删除失败" }
    }

    /** 删除目录，返回被删除的文件数 */
    fun deleteFolder(relativePath: String): Result<Int> = runCatching {
        val dir = fileFor(relativePath)
        require(dir.isDirectory) { "目录不存在" }
        require(relativePath.isNotBlank()) { "不能删除工作区根目录" }
        val count = dir.walkTopDown().count { it.isFile }
        require(dir.deleteRecursively()) { "删除失败" }
        count
    }

    /** 重命名/移动文件或目录；目标已存在时失败 */
    fun rename(oldPath: String, newPath: String): Result<Unit> = runCatching {
        val source = fileFor(oldPath)
        val target = fileFor(newPath)
        require(oldPath != newPath) { "路径未变化" }
        require(source.exists()) { "源路径不存在" }
        require(!target.exists()) { "目标已存在" }
        target.parentFile?.mkdirs()
        if (!source.renameTo(target)) {
            require(source.isFile) { "目录移动失败" }
            target.writeText(source.readText())
            require(source.delete()) { "移动后删除源文件失败" }
        }
    }

    /** 移动文件/目录到目标目录（targetFolder 为空表示工作区根） */
    fun move(relativePath: String, targetFolder: String): Result<Unit> = runCatching {
        val name = relativePath.substringAfterLast('/')
        val newPath = if (targetFolder.isBlank()) name else "$targetFolder/$name"
        rename(relativePath, newPath).getOrThrow()
    }

    /** 运行工作目录：项目内文件取顶层项目目录，根级文件取工作区根 */
    fun workDirFor(relativePath: String): File {
        val normalized = normalize(relativePath) ?: return baseDir
        val root = normalized.substringBefore('/', "")
        return if (root.isEmpty()) baseDir else File(baseDir, root)
    }

    /** 文件所属项目根（顶层目录名）；根级文件返回空串 */
    fun projectRootFor(relativePath: String): String =
        normalize(relativePath)?.substringBefore('/', "") ?: ""

    /** 删除目录前统计关联文件数（供确认弹窗展示） */
    fun fileCountUnder(relativePath: String): Int =
        runCatching {
            val dir = fileFor(relativePath)
            if (dir.isFile) 1 else dir.walkTopDown().count { it.isFile }
        }.getOrDefault(0)

    // ---------- 内部遍历 ----------

    private fun walkFiles(dir: File, prefix: String, out: MutableList<WorkspaceFile>) {
        val children = dir.listFiles() ?: return
        children.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).forEach { child ->
            if (shouldSkip(child.name)) return@forEach
            val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (child.isDirectory) {
                walkFiles(child, rel, out)
            } else {
                out += WorkspaceFile(
                    relativePath = rel,
                    name = child.name,
                    isDirectory = false,
                    sizeBytes = child.length(),
                    lastModified = child.lastModified(),
                    lang = ScriptLang.fromFileName(child.name)
                )
            }
        }
    }

    private fun listDir(dir: File, prefix: String, depth: Int): List<WorkspaceNode> {
        val children = dir.listFiles() ?: return emptyList()
        return children
            .filterNot { shouldSkip(it.name) }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            .map { child ->
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (child.isDirectory) {
                    WorkspaceNode(
                        relativePath = rel,
                        name = child.name,
                        depth = depth,
                        isDirectory = true,
                        children = listDir(child, rel, depth + 1)
                    )
                } else {
                    WorkspaceNode(
                        relativePath = rel,
                        name = child.name,
                        depth = depth,
                        isDirectory = false,
                        file = WorkspaceFile(
                            relativePath = rel,
                            name = child.name,
                            isDirectory = false,
                            sizeBytes = child.length(),
                            lastModified = child.lastModified(),
                            lang = ScriptLang.fromFileName(child.name)
                        )
                    )
                }
            }
    }

    companion object {
        private const val MAX_TEXT_BYTES = 8L * 1024 * 1024
        private val SKIP_DIRS = setOf(".git", "node_modules", "__pycache__", ".gradle", ".idea")
        private val ILLEGAL_SEGMENT = Regex("[\\\\:*?\"<>|\\x00-\\x1f]")

        /** 把用户输入规范为相对路径；拒绝绝对路径、..、空段与非法字符 */
        fun normalize(raw: String): String? {
            val replaced = raw.trim().replace('\\', '/')
            if (replaced.isEmpty()) return ""
            if (replaced.startsWith("/")) return null
            val segments = replaced.split('/').filter { it.isNotEmpty() }
            if (segments.isEmpty()) return null
            if (segments.any { it == "." || it == ".." }) return null
            if (segments.any { it.length > 120 || ILLEGAL_SEGMENT.containsMatchIn(it) }) return null
            if (segments.any { it.startsWith(".") }) return null
            return segments.joinToString("/")
        }

        private fun shouldSkip(name: String): Boolean =
            name.startsWith(".") || name in SKIP_DIRS
    }
}
