package com.panel.app.ui.components

import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 超过该字符数时关闭 TextMate 语法分析，仅使用 Sora 的纯文本视口渲染 */
const val SORA_MAX_SYNTAX_CHARS = 512 * 1024

/** 供 Compose 页面调用的 Sora 编辑器句柄 */
class SoraEditorHandle internal constructor() {

    internal var editor: CodeEditor? = null
    internal var appliedDark: Boolean? = null
    internal var appliedFontSize: Int? = null
    internal var appliedWordWrap: Boolean? = null
    internal var appliedEditable: Boolean? = null
    internal var appliedScope: String? = null

    /** 读取当前完整文本（保存/分享/复制时调用，避免持续镜像大文本） */
    fun currentText(): String = editor?.text?.toString() ?: ""

    fun matchCount(): Int = runCatching {
        editor?.searcher?.matchedPositionCount ?: 0
    }.getOrDefault(0)

    fun currentMatchIndex(): Int = runCatching {
        editor?.searcher?.currentMatchedPositionIndex ?: -1
    }.getOrDefault(-1)

    /** 跳到下一处搜索并返回当前匹配下标 */
    fun nextSearch(): Int = runCatching {
        val editor = editor ?: return -1
        editor.searcher.gotoNext()
        editor.ensureSelectionVisible()
        editor.searcher.currentMatchedPositionIndex
    }.getOrDefault(-1)

    /** 跳到上一处搜索并返回当前匹配下标 */
    fun previousSearch(): Int = runCatching {
        val editor = editor ?: return -1
        editor.searcher.gotoPrevious()
        editor.ensureSelectionVisible()
        editor.searcher.currentMatchedPositionIndex
    }.getOrDefault(-1)

    /** 跳转到指定行（1-based），用于内容搜索结果定位 */
    fun jumpToLine(line: Int) {
        val editor = editor ?: return
        val target = (line - 1).coerceIn(0, (editor.lineCount - 1).coerceAtLeast(0))
        editor.jumpToLine(target)
    }

    fun requestFocus() {
        editor?.requestFocus()
    }
}

/**
 * Sora Editor 的 Compose 封装。
 *
 * 使用 Sora 自带的虚拟化渲染、行号、自动换行与搜索高亮，
 * 不再使用 Compose Text/TextField 渲染大文件。
 */
@Composable
fun SoraCodeEditor(
    content: String,
    fileName: String,
    editable: Boolean,
    wordWrap: Boolean,
    fontSizeSp: Int,
    isDark: Boolean,
    searchQuery: String,
    modifier: Modifier = Modifier,
    initialLine: Int = 0,
    onReady: (SoraEditorHandle) -> Unit = {},
    onSearchState: (count: Int, index: Int) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val handle = remember { SoraEditorHandle() }
    var editorRef by remember { mutableStateOf<CodeEditor?>(null) }
    var ready by remember { mutableStateOf(false) }

    // 只等基础主题/资源就绪；语法编译放到内容渲染之后异步进行
    LaunchedEffect(Unit) {
        val start = SystemClock.uptimeMillis()
        withContext(Dispatchers.IO) {
            SoraEditorInitializer.ensureInitialized(context.applicationContext)
        }
        Log.w(
            "SoraEditor",
            "编辑器基础准备完成 ${SystemClock.uptimeMillis() - start}ms ($fileName)"
        )
        ready = true
    }

    if (!ready) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(8.dp))
                Text(
                    "正在初始化代码查看器...",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    AndroidView(
        factory = { ctx ->
            SoraEditorInitializer.applyTheme(isDark)
            val editor = CodeEditor(ctx).apply {
                typefaceText = Typeface.MONOSPACE
                setTabWidth(4)
                setLineNumberEnabled(true)
                setWordwrap(wordWrap)
                setEditable(editable)
                setTextSize(fontSizeSp.toFloat())
                setText(content)
                tag = content
                if (content.length > SORA_MAX_SYNTAX_CHARS) {
                    // 超大文件关闭 TextMate 分析，避免后台全量分词拖慢首屏；
                    // Sora 本身仍然只绘制可视区域的文本。
                    Log.w("SoraEditor", "大文件纯文本模式: ${content.length} 字符 ($fileName)")
                }
                runCatching {
                    colorScheme = TextMateColorScheme.create(ThemeRegistry.getInstance())
                }.onSuccess {
                    Log.i("SoraEditor", "主题已应用: dark=$isDark")
                }.onFailure {
                    Log.e("SoraEditor", "主题应用失败: dark=$isDark", it)
                }
                // 语法已在后台预热完成时，首帧直接带上高亮；未就绪则等内容渲染后异步补上
                val scope = scopeNameFor(fileName)
                if (scope != null && content.length <= SORA_MAX_SYNTAX_CHARS &&
                    SoraEditorInitializer.isLanguageLoaded(scope)
                ) {
                    runCatching {
                        setEditorLanguage(TextMateLanguage.create(scope, false))
                        handle.appliedScope = scope
                    }.onFailure {
                        Log.e("SoraEditor", "语法应用失败: $scope ($fileName)", it)
                    }
                }
            }
            handle.editor = editor
            handle.appliedDark = isDark
            handle.appliedFontSize = fontSizeSp
            handle.appliedWordWrap = wordWrap
            handle.appliedEditable = editable
            editorRef = editor
            onReady(handle)
            editor
        },
        update = { editor ->
            // 仅当外部内容变化时重设，避免覆盖用户正在编辑的内容
            if (editor.tag != content) {
                editor.setText(content)
                editor.tag = content
            }
            if (handle.appliedEditable != editable) {
                editor.setEditable(editable)
                if (!editable) editor.clearFocus()
                handle.appliedEditable = editable
            }
            if (handle.appliedWordWrap != wordWrap) {
                editor.setWordwrap(wordWrap)
                handle.appliedWordWrap = wordWrap
            }
            if (handle.appliedFontSize != fontSizeSp) {
                editor.setTextSize(fontSizeSp.toFloat())
                handle.appliedFontSize = fontSizeSp
            }
            if (handle.appliedDark != isDark) {
                SoraEditorInitializer.applyTheme(isDark)
                runCatching {
                    editor.colorScheme = TextMateColorScheme.create(ThemeRegistry.getInstance())
                }
                handle.appliedDark = isDark
            }
        },
        modifier = modifier,
        onRelease = { editor ->
            editor.release()
            if (editorRef === editor) editorRef = null
            if (handle.editor === editor) handle.editor = null
        }
    )

    // 语法高亮异步加载：内容先渲染出来，语法编译完成后再应用高亮
    LaunchedEffect(fileName, content.length, editorRef) {
        val editor = editorRef ?: return@LaunchedEffect
        val scope = scopeNameFor(fileName) ?: return@LaunchedEffect
        if (content.length > SORA_MAX_SYNTAX_CHARS) return@LaunchedEffect
        if (handle.appliedScope == scope) return@LaunchedEffect
        val start = SystemClock.uptimeMillis()
        val language = withContext(Dispatchers.IO) {
            SoraEditorInitializer.ensureLanguage(context.applicationContext, scope)
            runCatching { TextMateLanguage.create(scope, false) }.getOrNull()
        }
        if (editorRef !== editor || language == null) return@LaunchedEffect
        runCatching {
            editor.setEditorLanguage(language)
            handle.appliedScope = scope
            Log.w(
                "SoraEditor",
                "语法高亮就绪: $scope ${SystemClock.uptimeMillis() - start}ms ($fileName)"
            )
        }.onFailure {
            Log.e("SoraEditor", "语法加载失败: $scope ($fileName)", it)
        }
    }

    LaunchedEffect(initialLine, editorRef) {
        val editor = editorRef ?: return@LaunchedEffect
        if (initialLine > 0) {
            val target = (initialLine - 1).coerceIn(0, (editor.lineCount - 1).coerceAtLeast(0))
            editor.jumpToLine(target)
        }
    }

    LaunchedEffect(searchQuery, editorRef) {
        val editor = editorRef ?: return@LaunchedEffect
        if (searchQuery.isBlank()) {
            runCatching { editor.searcher.stopSearch() }
            onSearchState(0, -1)
            return@LaunchedEffect
        }
        runCatching {
            editor.searcher.stopSearch()
            editor.searcher.setCyclicJumping(true)
            editor.searcher.search(
                searchQuery,
                EditorSearcher.SearchOptions(true, false)
            )
        }
        // Sora 在独立线程搜索，轮询到结果可用后再同步一次状态
        var reportedCount = -1
        var reportedIndex = -2
        repeat(50) {
            delay(100)
            val count = runCatching { editor.searcher.matchedPositionCount }.getOrDefault(0)
            val index = runCatching { editor.searcher.currentMatchedPositionIndex }.getOrDefault(-1)
            if (count != reportedCount || index != reportedIndex) {
                reportedCount = count
                reportedIndex = index
                onSearchState(count, index)
            }
            if (count > 0) {
                val selected = runCatching { editor.searcher.isMatchedPositionSelected }
                    .getOrDefault(false)
                if (!selected) {
                    runCatching {
                        editor.searcher.gotoNext()
                        editor.ensureSelectionVisible()
                    }
                    val current = runCatching { editor.searcher.currentMatchedPositionIndex }
                        .getOrDefault(-1)
                    onSearchState(count, current)
                }
                return@LaunchedEffect
            }
        }
    }
}

private fun scopeNameFor(fileName: String): String? {
    return when (fileName.substringAfterLast('.', "").lowercase()) {
        "js", "ts" -> "source.js"
        "py" -> "source.python"
        "sh", "bash" -> "source.shell"
        "json" -> "source.json"
        else -> null
    }
}
