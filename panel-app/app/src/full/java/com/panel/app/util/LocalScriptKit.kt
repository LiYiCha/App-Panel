package com.panel.app.util

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.panel.app.data.local.LocalEnvStore
import com.panel.app.data.local.LocalTask
import com.panel.app.data.local.LocalTaskLogs
import com.panel.app.data.local.LocalTaskStore
import com.panel.corescript.deps.JsDepManager
import com.panel.corescript.deps.PyDepManager
import com.panel.corescript.engine.ScriptLang
import com.panel.corescript.engine.ScriptNetworkMode
import com.panel.corescript.engine.ScriptNetworkPolicy
import com.panel.corescript.runner.ScriptRunnerService
import com.panel.corescript.store.LocalScriptStore
import com.panel.corescript.store.LocalWorkspaceStore
import com.panel.corescript.store.RunLogStore
import java.io.File
import java.util.UUID

/**
 * 本地脚本能力集：引擎层单例的装配点，在 Application.onCreate 初始化一次。
 * 脚本运行输出只写任务日志，不再镜像到调试控制台（调试控制台只保留
 * 网络 / 应用事件 / 异常三类记录）。
 */
object LocalScriptKit {

    lateinit var store: LocalScriptStore
        private set

    /** 真实目录工作区（新本地模式） */
    lateinit var workspace: LocalWorkspaceStore
        private set

    /** 本地任务（一个脚本可挂多个任务） */
    lateinit var tasks: LocalTaskStore
        private set

    /** 本地变量（运行时注入） */
    lateinit var envs: LocalEnvStore
        private set

    lateinit var pyDeps: PyDepManager
        private set

    /** JS 运行时依赖（npm 纯 JS 包） */
    lateinit var jsDeps: JsDepManager
        private set

    /**
     * 工作区版本号：仓库拉取等「不在文件页内」的写入完成后自增，
     * 文件页据此重新加载列表（Compose 快照状态）。
     */
    var workspaceRevision by mutableIntStateOf(0)
        private set

    fun bumpWorkspaceRevision() {
        workspaceRevision++
    }

    fun repairDependencyLocks(): Result<Unit> {
        jsDeps.repairLock().getOrElse { return Result.failure(it) }
        return pyDeps.repairLock()
    }

    /** 运行记录管理（历史日志列表/回放/删除） */
    fun runLogStore(context: Context): RunLogStore =
        RunLogStore(File(context.filesDir, "run_logs"))

    /** 运行工作区中的一个脚本文件（自动注入本地变量与项目工作目录） */
    fun startFile(
        context: Context,
        relativePath: String,
        args: List<String> = emptyList(),
        notifyOnFinish: Boolean = true,
        taskId: String? = null,
        networkPolicy: ScriptNetworkPolicy = ScriptNetworkPolicy()
    ): Result<String> = runCatching {
        val file = workspace.fileFor(relativePath)
        require(file.isFile) { "脚本不存在: $relativePath" }
        val lang = ScriptLang.fromFileName(relativePath)
            ?: error("仅支持运行 .js / .py 文件")
        ScriptRunnerService.start(
            context = context,
            lang = lang,
            scriptFile = file,
            args = args,
            notifyOnFinish = notifyOnFinish,
            workDir = workspace.workDirFor(relativePath),
            env = envs.enabledMap(),
            taskId = taskId,
            networkPolicy = networkPolicy
        )
    }

    /**
     * 调试运行编辑器缓冲区内容：内容写到缓存目录的临时文件后运行，
     * **不写入也不修改工作区真实文件**；工作目录、变量注入与正式运行一致。
     * @return (runId, 临时文件)
     */
    fun startBuffer(
        context: Context,
        relativePath: String,
        content: String,
        args: List<String> = emptyList()
    ): Result<Pair<String, File>> = runCatching {
        val lang = ScriptLang.fromFileName(relativePath)
            ?: error("仅支持运行 .js / .py 文件")
        // 必须落在 filesDir 下：运行服务只接受工作区内的脚本路径
        val root = File(context.filesDir, "debug_runs").apply { mkdirs() }
        val tmpDir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        val tmpFile = File(tmpDir, relativePath.substringAfterLast('/'))
        tmpFile.writeText(content)
        val runId = ScriptRunnerService.start(
            context = context,
            lang = lang,
            scriptFile = tmpFile,
            args = args,
            notifyOnFinish = false,
            workDir = workspace.workDirFor(relativePath),
            env = envs.enabledMap()
        )
        // 顺带清理历史调试临时文件（保留 6 小时内，避免正在运行的脚本文件被删）
        val cutoff = System.currentTimeMillis() - 6 * 60 * 60 * 1000L
        runCatching {
            root.listFiles()?.forEach { dir ->
                if (dir != tmpDir && dir.lastModified() < cutoff) dir.deleteRecursively()
            }
        }
        runId to tmpFile
    }

    /** 运行一个本地任务，并记录最近运行时间 */
    fun startTask(context: Context, task: LocalTask): Result<String> =
        startFile(
            context = context,
            relativePath = task.scriptPath,
            args = task.args,
            notifyOnFinish = task.notifyOnFinish,
            taskId = task.id,
            networkPolicy = runCatching {
                ScriptNetworkPolicy(
                    mode = ScriptNetworkMode.valueOf(task.networkMode),
                    allowedHosts = task.allowedHosts.toSet(),
                    allowPrivateIps = task.allowPrivateIps
                )
            }.getOrDefault(ScriptNetworkPolicy())
        ).onSuccess { tasks.markRun(task.id) }

    /** 停止某次运行（批量停止按任务最近一次 runId 调用） */
    fun stopRun(context: Context, runId: String) = ScriptRunnerService.stop(context, runId)

    fun init(context: Context) {
        store = LocalScriptStore(File(context.filesDir, "local_scripts"))
        workspace = LocalWorkspaceStore(File(context.filesDir, "local_workspace"))
        tasks = LocalTaskStore(context)
        envs = LocalEnvStore(context)
        // 按保留天数清理历史运行日志（默认 3 天）
        runCatching { LocalTaskLogs.prune(context) }
        pyDeps = PyDepManager(
            File(context.filesDir, "py_deps"),
            mirrorProvider = {
                // 每次下载时动态取当前 PyPI 镜像源（设置页改动即时生效）
                MirrorManager.selectedPyPiOrigin()
            }
        )
        jsDeps = JsDepManager(
            File(context.filesDir, "js_deps"),
            mirrorProvider = {
                // 每次下载时动态取当前 npm 镜像源（设置页改动即时生效）
                MirrorManager.selectedNpmOrigin()
            }
        )
    }
}
