package com.panel.app.ui.components

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.DefaultGrammarDefinition
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import org.eclipse.tm4e.core.registry.IGrammarSource
import org.eclipse.tm4e.core.registry.IThemeSource

/**
 * Sora Editor 的全局初始化。
 *
 * 主题/文件解析器只初始化一次；语法按打开文件的语言懒加载，
 * 避免首次打开脚本时把 JS/Python/Shell/JSON 全部编译一遍。
 */
object SoraEditorInitializer {

    private const val TAG = "SoraEditor"
    const val THEME_LIGHT = "quietlight"
    const val THEME_DARK = "darcula"

    private data class LanguageSpec(
        val name: String,
        val scope: String,
        val grammar: String,
        val configuration: String? = null
    )

    private val LANGUAGE_SPECS = listOf(
        LanguageSpec(
            "javascript", "source.js",
            "textmate/javascript/syntaxes/JavaScript.tmLanguage.json",
            "textmate/javascript/language-configuration.json"
        ),
        LanguageSpec(
            "python", "source.python",
            "textmate/python/syntaxes/python.tmLanguage.json",
            "textmate/python/language-configuration.json"
        ),
        LanguageSpec(
            "shell", "source.shell",
            "textmate/shell/syntaxes/shell-unix-bash.tmLanguage.json",
            "textmate/shell/language-configuration.json"
        ),
        LanguageSpec(
            "json", "source.json",
            "textmate/json/syntaxes/JSON.tmLanguage.json"
        )
    ).associateBy { it.scope }

    @Volatile
    private var initialized = false

    private val loadedScopes = mutableSetOf<String>()

    fun isInitialized(): Boolean = initialized

    fun isLanguageLoaded(scope: String): Boolean = synchronized(this) {
        scope in loadedScopes
    }

    /**
     * 后台预热常用语法（Python / JavaScript）。
     * 语法正则编译在部分设备上需要数秒，提前在进程启动后完成，
     * 打开脚本时可直接使用已编译语法，避免首开等待。
     */
    fun preloadCommonLanguages(context: Context) {
        ensureInitialized(context)
        listOf("source.python", "source.js").forEach { scope ->
            runCatching { ensureLanguage(context.applicationContext, scope) }
                .onFailure { Log.w(TAG, "预加载语法失败: $scope", it) }
        }
    }

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val start = SystemClock.uptimeMillis()
            runCatching {
                FileProviderRegistry.getInstance()
                    .addFileProvider(AssetsFileResolver(context.applicationContext.assets))
            }.onFailure { Log.e(TAG, "注册 assets 解析器失败", it) }

            runCatching {
                loadTheme("textmate/$THEME_LIGHT.json", THEME_LIGHT, dark = false)
            }.onFailure { Log.w(TAG, "加载浅色主题失败", it) }
            runCatching {
                loadTheme("textmate/$THEME_DARK.json", THEME_DARK, dark = true)
            }.onFailure { Log.w(TAG, "加载深色主题失败", it) }

            initialized = true
            Log.w(TAG, "Sora 基础初始化完成 ${SystemClock.uptimeMillis() - start}ms")
        }
    }

    /**
     * 按 scope 懒加载语法；同一 scope 只加载一次。
     * 必须在 IO 线程调用，因为语法文件解析和正则编译可能较重。
     */
    fun ensureLanguage(context: Context, scope: String) {
        if (!initialized) ensureInitialized(context)
        val spec = LANGUAGE_SPECS[scope] ?: return
        synchronized(this) {
            if (scope in loadedScopes) return
            val start = SystemClock.uptimeMillis()
            runCatching {
                val stream = FileProviderRegistry.getInstance()
                    .tryGetInputStream(spec.grammar)
                    ?: error("语法文件不存在: ${spec.grammar}")
                val source = IGrammarSource.fromInputStream(
                    stream,
                    spec.grammar,
                    Charsets.UTF_8
                )
                val definition = if (spec.configuration != null) {
                    DefaultGrammarDefinition.withLanguageConfiguration(
                        source,
                        spec.configuration,
                        spec.name,
                        spec.scope
                    )
                } else {
                    DefaultGrammarDefinition.withGrammarSource(source, spec.name, spec.scope)
                }
                GrammarRegistry.getInstance().loadGrammars(listOf(definition))
                loadedScopes.add(scope)
                Log.w(
                    TAG,
                    "语法已加载: $scope ${SystemClock.uptimeMillis() - start}ms"
                )
            }.onFailure {
                Log.e(TAG, "语法加载失败: $scope", it)
            }
        }
    }

    /** 切换 TextMate 当前主题；必须在创建 TextMateColorScheme 前调用 */
    fun applyTheme(isDark: Boolean) {
        runCatching {
            ThemeRegistry.getInstance().setTheme(if (isDark) THEME_DARK else THEME_LIGHT)
        }.onFailure { Log.w(TAG, "切换主题失败", it) }
    }

    private fun loadTheme(path: String, name: String, dark: Boolean) {
        val stream = FileProviderRegistry.getInstance().tryGetInputStream(path)
        if (stream == null) {
            Log.w(TAG, "主题文件不存在: $path")
            return
        }
        val source = IThemeSource.fromInputStream(stream, path, null)
        val model = ThemeModel(source, name).apply { setDark(dark) }
        ThemeRegistry.getInstance().loadTheme(model, false)
    }
}
