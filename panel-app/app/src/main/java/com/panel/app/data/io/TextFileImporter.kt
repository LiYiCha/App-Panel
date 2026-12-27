package com.panel.app.data.io

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 从系统文件选择器读取到的文本文件 */
data class ImportedTextFile(
    val fileName: String,
    val content: String,
    val sizeBytes: Long,
    val encoding: String
)

/** 多文件读取结果：成功文件 + 逐文件失败原因 */
data class ReadFilesResult(
    val files: List<ImportedTextFile>,
    val failures: List<Pair<String, String>>
)

/**
 * 脚本导入的统一文本读取器。
 *
 * 职责：
 * - 在 IO 线程读取 SAF Uri，限制单文件大小；
 * - 识别 BOM / UTF-8 / GB18030 / ISO-8859-1；
 * - 通过 NUL 字节拦截二进制文件；
 * - 清洗文件名并校验扩展名白名单。
 *
 * 不依赖 core-script，后续本地脚本库导入可直接复用。
 */
object TextFileImporter {

    /** 远程脚本允许导入的扩展名 */
    val REMOTE_SCRIPT_EXTENSIONS = setOf("js", "py", "sh", "ts", "json", "txt")

    private const val MAX_FILE_NAME_LENGTH = 100
    private const val BINARY_SNIFF_BYTES = 8 * 1024

    private val ILLEGAL_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\x00-\\x1f]")

    suspend fun readFiles(
        context: Context,
        uris: List<Uri>,
        allowedExtensions: Set<String>,
        maxBytes: Long
    ): Result<ReadFilesResult> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("未选择文件"))
        }
        val loaded = mutableListOf<ImportedTextFile>()
        val failures = mutableListOf<Pair<String, String>>()
        uris.forEachIndexed { index, uri ->
            runCatching {
                readOne(context, uri, allowedExtensions, maxBytes)
            }.onSuccess { file ->
                loaded += file
            }.onFailure { e ->
                if (e is CancellationException) throw e
                val name = runCatching { queryNameAndSize(context, uri).first }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: "文件${index + 1}"
                failures += name to (e.message ?: "读取失败")
            }
        }
        if (loaded.isEmpty()) {
            val detail = failures.joinToString("；") { "${it.first}: ${it.second}" }
            return@withContext Result.failure(
                IllegalStateException(detail.ifBlank { "读取文件失败" })
            )
        }
        Result.success(ReadFilesResult(loaded, failures))
    }

    private fun readOne(
        context: Context,
        uri: Uri,
        allowedExtensions: Set<String>,
        maxBytes: Long
    ): ImportedTextFile {
        val (rawName, reportedSize) = queryNameAndSize(context, uri)
        val name = sanitizeFileName(rawName, allowedExtensions)
            ?: throw IllegalArgumentException(
                "不支持的文件类型（仅支持 ${allowedExtensions.joinToString("/")}）"
            )
        if (reportedSize != null && reportedSize > maxBytes) {
            throw IllegalArgumentException("文件超过 ${formatLimit(maxBytes)} 上限")
        }
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            readBounded(input, maxBytes)
        } ?: throw IllegalArgumentException("无法打开文件")

        if (detectBom(bytes) == null && looksBinary(bytes)) {
            throw IllegalArgumentException("检测到二进制内容，请选择文本脚本")
        }
        val (content, encoding) = decodeText(bytes)
        return ImportedTextFile(
            fileName = name,
            content = content,
            sizeBytes = bytes.size.toLong(),
            encoding = encoding
        )
    }

    private fun queryNameAndSize(context: Context, uri: Uri): Pair<String?, Long?> {
        var name: String? = null
        var size: Long? = null
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        name = cursor.getString(nameIdx)
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        size = cursor.getLong(sizeIdx)
                    }
                }
            }
        }
        if (name.isNullOrBlank()) {
            name = uri.lastPathSegment
                ?.substringAfterLast('/')
                ?.substringAfterLast(':')
        }
        return name to size
    }

    private fun readBounded(input: InputStream, maxBytes: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException("文件超过 ${formatLimit(maxBytes)} 上限")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * 清洗文件名并校验扩展名。
     * 保留扩展名，去掉路径分隔符、非法字符、开头的点，超长时截断主体。
     */
    fun sanitizeFileName(raw: String?, allowedExtensions: Set<String>): String? {
        val base = raw
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val ext = base.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty() || ext !in allowedExtensions) return null
        var stem = base.substring(0, base.length - ext.length - 1)
            .replace(ILLEGAL_NAME_CHARS, "_")
            .trim()
            .trimStart('.')
        if (stem.isBlank()) stem = "imported"
        val maxStem = MAX_FILE_NAME_LENGTH - ext.length - 1
        if (stem.length > maxStem) stem = stem.take(maxStem)
        return "$stem.$ext"
    }

    /** 识别 BOM；无 BOM 返回 null */
    private fun detectBom(bytes: ByteArray): String? = when {
        bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte() -> "UTF-8"
        bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xFE.toByte() -> "UTF-16LE"
        bytes.size >= 2 &&
            bytes[0] == 0xFE.toByte() &&
            bytes[1] == 0xFF.toByte() -> "UTF-16BE"
        else -> null
    }

    private fun looksBinary(bytes: ByteArray): Boolean {
        val limit = minOf(bytes.size, BINARY_SNIFF_BYTES)
        for (i in 0 until limit) {
            if (bytes[i] == 0.toByte()) return true
        }
        return false
    }

    /**
     * 解码文本：BOM → 严格 UTF-8 → GB18030 → ISO-8859-1。
     * @return 内容 to 实际使用的编码名称
     */
    fun decodeText(bytes: ByteArray): Pair<String, String> {
        when (detectBom(bytes)) {
            "UTF-8" -> return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8) to "UTF-8 BOM"
            "UTF-16LE" -> return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE) to "UTF-16LE"
            "UTF-16BE" -> return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE) to "UTF-16BE"
        }
        decodeStrict(bytes, StandardCharsets.UTF_8)?.let { return it to "UTF-8" }
        val gb18030 = runCatching { Charset.forName("GB18030") }.getOrNull()
        if (gb18030 != null) {
            decodeStrict(bytes, gb18030)?.let { return it to "GB18030" }
        }
        return String(bytes, StandardCharsets.ISO_8859_1) to "ISO-8859-1"
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? {
        return try {
            charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            null
        }
    }

    private fun formatLimit(bytes: Long): String =
        if (bytes >= 1024 * 1024) "${bytes / (1024 * 1024)}MB" else "${bytes / 1024}KB"
}
