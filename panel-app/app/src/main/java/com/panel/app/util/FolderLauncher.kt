package com.panel.app.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/**
 * 用第三方应用打开目录内可读文件（照搬 Sesame-TK 已验证可用的 FolderLauncher 方案）：
 * 不对目录本身发 content:// URI —— 目录 URI 配上非标准 MIME（resource/folder）会被
 * 注册了 application 前缀通配的 APK 安装器抢走；改为对目录内最新一个真实文件生成
 * FileProvider URI，并按文件扩展名使用具体 MIME，避免通配 MIME 再次把 APK 安装器带进候选列表。
 * APK 文件被排除，防止“打开目录”误触发安装。
 */
object FolderLauncher {

    private const val TAG = "FolderLauncher"

    fun open(context: Context, path: String) {
        // 调试控制台：目录操作单独成链，明确显示「无网络请求」，避免再把请求错配到目录操作上
        com.panel.app.data.logger.AppLogger.beginTrace("打开目录", mapOf("path" to path))
        val targetFile = File(path).candidateFile()
        if (targetFile == null) {
            com.panel.app.data.logger.AppLogger.appEvent(
                "FolderLauncher",
                "目录为空: $path",
                level = com.panel.app.data.logger.DebugLevel.WARN
            )
            Log.w(TAG, "目录内无可用文件: $path")
            Toast.makeText(context, "目录为空: $path", Toast.LENGTH_LONG).show()
            return
        }

        val contentUri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", targetFile)
        } catch (e: Exception) {
            com.panel.app.data.logger.AppLogger.appEvent(
                "FolderLauncher",
                "生成 URI 失败: ${e.message}",
                level = com.panel.app.data.logger.DebugLevel.ERROR
            )
            Log.e(TAG, "生成 URI 失败: ${e.message}")
            Toast.makeText(context, "路径: ${targetFile.absolutePath}", Toast.LENGTH_LONG).show()
            return
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, mimeTypeFor(targetFile))
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_ACTIVITY_NEW_TASK
            )
            clipData = ClipData.newRawUri(targetFile.name, contentUri)
        }

        try {
            val chooser = Intent.createChooser(intent, "选择其他应用打开")
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(chooser)
            com.panel.app.data.logger.AppLogger.appEvent(
                "FolderLauncher",
                "已发起打开: ${targetFile.name}"
            )
        } catch (e: ActivityNotFoundException) {
            com.panel.app.data.logger.AppLogger.appEvent(
                "FolderLauncher",
                "无可用应用打开: ${targetFile.name}",
                level = com.panel.app.data.logger.DebugLevel.WARN
            )
            Log.e(TAG, "无可用应用: ${e.message}")
            Toast.makeText(context, "路径: ${targetFile.absolutePath}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            com.panel.app.data.logger.AppLogger.appEvent(
                "FolderLauncher",
                "选择应用打开失败: ${e.message}",
                level = com.panel.app.data.logger.DebugLevel.WARN
            )
            Log.e(TAG, "选择应用打开失败: ${e.message}")
            Toast.makeText(context, "路径: ${targetFile.absolutePath}", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * FileProvider 只能对实际文件生成可用 URI：目录内有文件则取最新的一个，
     * 只有子目录时递归取子目录内最新的一个，全为空时返回 null。
     * 明确排除 APK，避免“打开目录”被系统当成安装包请求。
     */
    private fun File.candidateFile(): File? {
        val files = listFiles() ?: return null
        files.filter { it.isFile && !it.name.endsWith(".apk", ignoreCase = true) }
            .maxByOrNull { it.lastModified() }
            ?.let { return it }
        return files.filter { it.isDirectory }.firstNotNullOfOrNull { it.candidateFile() }
    }

    /** 按扩展名给出具体 MIME，避免通配 MIME 把 APK 安装器带进候选列表 */
    private fun mimeTypeFor(file: File): String = when (file.extension.lowercase()) {
        "log", "txt", "md" -> "text/plain"
        "json", "jsonl" -> "application/json"
        "xml" -> "text/xml"
        "html", "htm" -> "text/html"
        "zip" -> "application/zip"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        else -> "application/octet-stream"
    }
}
