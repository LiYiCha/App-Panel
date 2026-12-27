package com.panel.corescript.engine

import java.io.File
import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address

/** 脚本语言 */
enum class ScriptLang(val extension: String, val label: String) {
    JS("js", "JavaScript"),
    PYTHON("py", "Python");

    companion object {
        /** 根据文件名识别语言，无法识别返回 null */
        fun fromFileName(name: String): ScriptLang? = when {
            name.endsWith(".js", ignoreCase = true) -> JS
            name.endsWith(".py", ignoreCase = true) -> PYTHON
            else -> null
        }
    }
}

/** 单次脚本运行请求 */
data class ScriptRunRequest(
    val runId: String,
    val lang: ScriptLang,
    val entryFile: File,
    /** 工作目录：相对路径基准与本地模块解析根目录 */
    val workDir: File,
    /** 运行时依赖目录：Python 注入 sys.path；JS 读取已安装的 npm 包注册 require 模块 */
    val depsDir: File? = null,
    val args: List<String> = emptyList(),
    /** 本地变量注入：Python 写入 os.environ；JS 暴露 process.env */
    val env: Map<String, String> = emptyMap(),
    val networkPolicy: ScriptNetworkPolicy = ScriptNetworkPolicy()
)

enum class ScriptNetworkMode { ANY, HTTPS_ONLY, ALLOWLIST }

object ScriptRuntimeSettings {
    @Volatile
    var redactSecrets: Boolean = true
}

data class ScriptNetworkPolicy(
    val mode: ScriptNetworkMode = ScriptNetworkMode.ANY,
    val allowedHosts: Set<String> = emptySet(),
    val allowPrivateIps: Boolean = true
) {
    fun allows(url: String): Boolean = try {
        val parsed = java.net.URI(url)
        val scheme = parsed.scheme?.lowercase() ?: return false
        val host = parsed.host?.lowercase() ?: return false
        if (mode == ScriptNetworkMode.HTTPS_ONLY && scheme != "https") return false
        if (mode == ScriptNetworkMode.ALLOWLIST && allowedHosts.none {
                val allowed = it.trim().lowercase().trimEnd('.')
                allowed.isNotEmpty() && (host == allowed || host.endsWith(".$allowed"))
            }) return false
        // Block literal private addresses without DNS. DNS resolution must not run on UI thread.
        if (!allowPrivateIps) {
            // Avoid DNS on caller thread. Private-name resolution is intentionally not promised;
            // enforce address blocks for literal IPv4/IPv6 hosts.
            val address = runCatching {
                if (host.contains(':')) InetAddress.getByName(host)
                else if (host.matches(Regex("[0-9.]+"))) InetAddress.getByName(host)
                else null
            }.getOrNull()
            if (address != null && (address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress)) return false
            if (address is Inet6Address && address.address.firstOrNull()?.toInt()?.and(0xfe) == 0xfc) return false
            if (address is Inet6Address && address.address.firstOrNull()?.toInt()?.and(0xff) == 0xff) return false
            if (address is Inet4Address) {
                val b = address.address.map { it.toInt() and 0xff }
                if (b[0] == 0 || b[0] == 10 || b[0] == 127 || b[0] >= 224 ||
                    (b[0] == 169 && b[1] == 254) || (b[0] == 172 && b[1] in 16..31) ||
                    (b[0] == 192 && b[1] == 168) ||
                    (b[0] == 100 && b[1] in 64..127) ||
                    (b[0] == 192 && b[1] == 0 && b[2] == 0) ||
                    (b[0] == 192 && b[1] == 0 && b[2] == 2) ||
                    (b[0] == 198 && b[1] in 18..19) ||
                    (b[0] == 198 && b[1] == 51 && b[2] == 100) ||
                    (b[0] == 203 && b[1] == 0 && b[2] == 113)) return false
            }
        }
        true
    } catch (_: Exception) { false }
}

/** 输出流类型 */
enum class OutputStream { STDOUT, STDERR }

/** 运行结束方式 */
enum class ExitKind { SUCCESS, FAILED, STOPPED }

/**
 * 暂停标志：Python 引擎在逐行 trace 回调中轮询置位状态实现真暂停。
 * 仅 Python 支持；JS 同步执行无法插手，其会话的 pause/resume 为空操作。
 */
class PauseFlag {
    private val paused = java.util.concurrent.atomic.AtomicBoolean(false)

    fun pause() {
        paused.set(true)
    }

    fun resume() {
        paused.set(false)
    }

    fun isPaused(): Boolean = paused.get()
}

/** 引擎输出回调，可能从引擎工作线程调用 */
interface ScriptRunListener {
    fun onOutput(runId: String, stream: OutputStream, text: String)
    fun onFinished(runId: String, exitKind: ExitKind, detail: String?)
}

/** 一次运行的会话句柄 */
interface ScriptSession {
    val runId: String

    /**
     * 请求中断。引擎尽力而为：阻塞中的原生调用返回后才真正退出。
     * 脚本内部可捕获中断异常做清理。
     */
    fun stop()

    /** 请求暂停（仅 Python 支持，JS 空操作）；暂停期间超时计时继续 */
    fun pause() {}

    /** 请求继续 */
    fun resume() {}
}

/** 脚本引擎抽象，JS / Python 各一个实现；每次运行创建独立实例，用完关闭 */
interface ScriptEngine : AutoCloseable {
    val lang: ScriptLang
    fun run(request: ScriptRunRequest, listener: ScriptRunListener): ScriptSession
}
