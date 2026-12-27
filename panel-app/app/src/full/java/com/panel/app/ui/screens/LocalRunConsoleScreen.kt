package com.panel.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.panel.app.ui.shared.LogLineUi
import com.panel.app.ui.shared.LogPage
import com.panel.app.util.LocalScriptKit
import com.panel.corescript.engine.ScriptLang
import com.panel.corescript.runner.ConsoleLine
import com.panel.corescript.runner.RunStatus
import com.panel.corescript.runner.ScriptRunBus
import com.panel.corescript.runner.ScriptRunnerService

/**
 * 本地运行控制台：数据来自 ScriptRunBus / 本地日志文件，
 * 页面本体与远程日志页共用 [LogPage]（搜索、字号缩放、跟随、复制/分享）。
 */
@Composable
fun LocalRunConsoleScreen(
    runId: String?,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    // 控制台内重新运行时切换关注对象（新 runId 覆盖路由参数）
    var activeRunId by remember { mutableStateOf(runId) }

    val currentRun by ScriptRunBus.currentRun.collectAsState()
    val revision by ScriptRunBus.revision.collectAsState()

    // 正在查看的运行：当前总线上是本运行则实时读取，否则回放日志文件
    val liveRun = currentRun?.takeIf { activeRunId == null || it.runId == activeRunId }
    val isLive = liveRun != null && currentRun?.runId == activeRunId

    val lines: List<ConsoleLine> = if (isLive) {
        remember(revision) { ScriptRunBus.currentLines }
    } else {
        remember(activeRunId) { activeRunId?.let { LocalScriptKit.runLogStore(context).read(it) } ?: emptyList() }
    }

    val status = liveRun?.status ?: RunStatus.FAILED // 无状态且无日志时按失败展示占位
    val isRunning = status == RunStatus.RUNNING || status == RunStatus.PAUSED
    var autoFollow by remember { mutableStateOf(true) }

    // 从输出定位脚本：解析「== 运行开始 xxx [Python/JavaScript] ==」行后在脚本库中查找文件
    val rerunScript = remember(lines) { resolveRerunScript(lines) }
    val title = liveRun?.scriptName ?: rerunScript?.first?.name ?: "运行控制台"

    val statusLabel = when (status) {
        RunStatus.RUNNING -> "运行中"
        RunStatus.PAUSED -> "已暂停"
        RunStatus.SUCCESS -> "成功"
        RunStatus.FAILED -> "失败"
        RunStatus.STOPPED -> "已停止"
    }
    LogPage(
        title = title,
        // 与远程日志页结构一致：状态收进副标题，不再单独占一张状态卡
        subtitle = buildString {
            append("本地脚本执行输出 · ").append(statusLabel)
            liveRun?.finishedDetail?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
        },
        // 时间戳并入正文行，行号列与远程日志页保持一致
        lines = remember(lines) {
            lines.map {
                LogLineUi(text = if (it.time.isBlank()) it.text else "${it.time} ${it.text}")
            }
        },
        onBack = onBack,
        isFollowing = autoFollow,
        onToggleFollowing = {
            autoFollow = !autoFollow
            Toast.makeText(
                context,
                if (autoFollow) "已开启自动跟随" else "已关闭自动跟随",
                Toast.LENGTH_SHORT
            ).show()
        },
        topBarActions = {
            if (isLive && isRunning) {
                if (liveRun.lang == ScriptLang.PYTHON) {
                    if (status == RunStatus.RUNNING) {
                        IconButton(
                            onClick = { ScriptRunnerService.pause(context, liveRun.runId) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = "暂停", modifier = Modifier.size(20.dp))
                        }
                    } else {
                        IconButton(
                            onClick = { ScriptRunnerService.resume(context, liveRun.runId) },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "继续", modifier = Modifier.size(20.dp))
                        }
                    }
                }
                IconButton(
                    onClick = { ScriptRunnerService.stop(context, liveRun.runId) },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Stop,
                        contentDescription = "停止",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            } else if (rerunScript != null) {
                IconButton(
                    onClick = {
                        val (script, _) = rerunScript
                        activeRunId = ScriptRunnerService.start(context, script.lang, script.file)
                    },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        Icons.Default.Refresh,
                        contentDescription = "运行 ${rerunScript.first.name}",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        },
        onCopyAll = { textLines ->
            copyLog(context, textLines.joinToString("\n"))
            Toast.makeText(context, "已复制 ${textLines.size} 行", Toast.LENGTH_SHORT).show()
        },
        onShareAll = { textLines ->
            shareLog(context, title, textLines.joinToString("\n"))
        },
        searchPlaceholder = "搜索日志内容",
        showLineNumbers = true,
        emptyText = if (isLive) "暂无输出" else "日志为空或已被清理"
    )
}

/** 复制到系统剪贴板 */
private fun copyLog(context: android.content.Context, text: String) {
    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
        as android.content.ClipboardManager
    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("run-log", text))
}

/** 以纯文本分享日志（超长时截断，避免超过 Binder 限制） */
private fun shareLog(context: android.content.Context, title: String, text: String) {
    val body = if (text.length > 200_000) text.take(200_000) + "\n…（已截断）" else text
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, title)
        putExtra(Intent.EXTRA_TEXT, body)
    }
    context.startActivity(Intent.createChooser(intent, "分享日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * 从日志行解析可重跑的脚本：匹配「== 运行开始 名称 [语言] ==」，
 * 在本地脚本库中按文件名查找，语言按扩展名核对。
 */
private fun resolveRerunScript(lines: List<ConsoleLine>): Pair<com.panel.corescript.store.LocalScript, ScriptLang>? {
    if (lines.isEmpty()) return null
    val regex = Regex("^== 运行开始 (.+) \\[(.+)\\] ==$")
    val startLine = lines.firstOrNull { regex.matches(it.text) } ?: return null
    val match = regex.find(startLine.text) ?: return null
    val (name, langLabel) = match.destructured
    val script = LocalScriptKit.store.list().firstOrNull { it.name == name } ?: return null
    val lang = ScriptLang.fromFileName(script.name)
        ?: ScriptLang.entries.firstOrNull { it.label == langLabel }
        ?: return null
    return script to lang
}

