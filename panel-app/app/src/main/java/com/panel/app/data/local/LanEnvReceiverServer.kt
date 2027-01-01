package com.panel.app.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.Keep
import com.google.gson.Gson
import com.panel.app.data.security.CredentialCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.Calendar
import kotlin.math.ln
import kotlin.random.Random

data class LanEnvPayload(
    val name: String = "",
    val value: String = "",
    val remarks: String = "",
    val enabled: Boolean = true
)

data class LanImportRequest(
    val mode: String = "merge",
    val envs: List<LanEnvPayload> = emptyList()
)

data class LanFilePayload(
    val path: String = "",
    val content: String = "",
    val overwrite: Boolean = false
)

data class LanFileImportRequest(
    val files: List<LanFilePayload> = emptyList()
)

/** 安全检测风险等级 */
enum class LanRiskLevel { SAFE, MEDIUM, HIGH }

data class LanSecurityFinding(
    val level: LanRiskLevel,
    val title: String,
    val detail: String
)

data class LanFileRiskReport(
    val path: String,
    val findings: List<LanSecurityFinding>
) {
    val maxLevel: LanRiskLevel
        get() = when {
            findings.any { it.level == LanRiskLevel.HIGH } -> LanRiskLevel.HIGH
            findings.any { it.level == LanRiskLevel.MEDIUM } -> LanRiskLevel.MEDIUM
            else -> LanRiskLevel.SAFE
        }
}

/** 局域网接收文件安全扫描器：检测恶意命令、外泄/执行特征、加密/混淆载荷与危险扩展名 */
object LanFileSecurityScanner {

    private val HIGH_RISK_EXTS = setOf(
        ".exe", ".dll", ".so", ".apk", ".dex", ".jar", ".bat", ".cmd", ".vbs", ".ps1", ".scr", ".com", ".msi"
    )
    private val MEDIUM_RISK_EXTS = setOf(
        ".zip", ".7z", ".rar", ".tar", ".gz", ".bz2", ".xz", ".enc", ".bin", ".dat", ".pem", ".key", ".p12", ".jks"
    )

    private val MALICIOUS_PATTERNS: List<Pair<Regex, Pair<String, String>>> = listOf(
        Regex("""rm\s+-[a-zA-Z]*r[a-zA-Z]*f\s+/(?:\s|$|\*)""") to (
            "高危破坏性命令" to "检测到疑似递归删除根目录 (rm -rf /) 命令"
        ),
        Regex("""\b(mkfs|fdisk|parted|dd\s+if=)""") to (
            "磁盘破坏性命令" to "检测到低级磁盘操作命令 (mkfs/dd/fdisk)"
        ),
        Regex("""(curl|wget)\b[^\n|]{0,160}\|\s*(sh|bash|ash|python|node)""", RegexOption.IGNORE_CASE) to (
            "远程下载直接执行" to "检测到从网络下载内容并直接通过管道执行"
        ),
        Regex("""\b(os\.system|subprocess\.(Popen|call|run|check_output)|Runtime\.getRuntime\(\)\.exec|child_process)\b""") to (
            "系统命令执行" to "检测到调用操作系统外部命令接口"
        ),
        Regex("""\b(nc\s+-e|bash\s+-i\s+>&|/dev/tcp/|powershell\s+-enc)""", RegexOption.IGNORE_CASE) to (
            "疑似反弹 Shell / 隐藏执行" to "检测到疑似远程控制或编码执行命令"
        ),
        Regex("""\beval\s*\(|\bexec\s*\(|new\s+Function\s*\(""") to (
            "动态代码执行" to "检测到 eval/exec/Function 动态执行，可能隐藏真实行为"
        ),
        Regex("""chmod\s+777\b""") to (
            "危险权限变更" to "检测到 chmod 777 放开全部权限"
        )
    )

    private val ENCRYPTED_OBFUSCATED_PATTERNS: List<Pair<Regex, Pair<String, String>>> = listOf(
        Regex("""-----BEGIN\s+(PGP|RSA|OPENSSH|EC|ENCRYPTED|PRIVATE)\b""") to (
            "检测到密钥或加密块" to "内容包含 PEM/PGP 私钥或加密数据头"
        ),
        Regex("""\b(pyarmor|marshal\.loads|zlib\.decompress|base64\.b64decode|CryptoJS\.AES\.decrypt)\b""", RegexOption.IGNORE_CASE) to (
            "检测到加密/混淆载荷" to "疑似经过 PyArmor、Base64、zlib 或 AES 加密/加壳混淆"
        ),
        Regex("""eval\s*\(\s*function\s*\(\s*p\s*,\s*a\s*,\s*c\s*,\s*k\s*,\s*e\s*,\s*d""") to (
            "JS Packer 混淆代码" to "检测到典型 JavaScript Packer 压缩混淆壳"
        ),
        Regex("""\b(Buffer\.from\([^)]*['"]base64['"]|atob\s*\()""") to (
            "Base64 解码载荷" to "检测到运行时 Base64 解码，建议确认解码后内容"
        )
    )

    private val JS_OBFUSCATED_IDENT = Regex("""_0x[a-fA-F0-9]{4,}""")
    private val LONG_ENCODED_RUN = Regex("""[A-Za-z0-9+/=]{800,}""")

    fun scanFile(file: LanFilePayload): LanFileRiskReport {
        val findings = mutableListOf<LanSecurityFinding>()
        val lowerPath = file.path.lowercase(Locale.US)
        val fileName = lowerPath.substringAfterLast('/')

        // 1. 扩展名检查
        if (HIGH_RISK_EXTS.any { lowerPath.endsWith(it) }) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.HIGH,
                    "危险可执行文件类型",
                    "文件名以高危可执行/动态库后缀结尾，不建议直接保存或运行"
                )
            )
        } else if (MEDIUM_RISK_EXTS.any { lowerPath.endsWith(it) }) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.MEDIUM,
                    "加密/二进制/压缩文件",
                    "该后缀通常为压缩包、密钥或加密文件，无法直接审查内部逻辑"
                )
            )
        }
        if (fileName.startsWith(".")) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.HIGH,
                    "隐藏文件/配置文件",
                    "以点号开头的隐藏文件可能会影响环境或脚本启动行为"
                )
            )
        }

        val content = file.content
        // 2. 空字节或高比例不可打印控制字符（疑似加密二进制/伪装文本）
        val controlCount = content.count { ch ->
            ch == '\u0000' || (ch.code < 32 && ch != '\n' && ch != '\r' && ch != '\t')
        }
        if (content.contains('\u0000') || (content.isNotEmpty() && controlCount.toFloat() / content.length > 0.03f)) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.HIGH,
                    "疑似加密或二进制数据",
                    "检测到空字节或异常比例控制字符，可能是加密文件或伪装成文本的二进制载荷"
                )
            )
        }

        // 3. 恶意/高危命令特征
        for ((regex, desc) in MALICIOUS_PATTERNS) {
            if (regex.containsMatchIn(content)) {
                findings.add(LanSecurityFinding(LanRiskLevel.HIGH, desc.first, desc.second))
            }
        }

        // 4. 加密/混淆特征
        for ((regex, desc) in ENCRYPTED_OBFUSCATED_PATTERNS) {
            if (regex.containsMatchIn(content)) {
                findings.add(LanSecurityFinding(LanRiskLevel.HIGH, desc.first, desc.second))
            }
        }
        // JS 混淆变量名：至少出现 4 次以上才告警，避免单个十六进制常量误报
        if (JS_OBFUSCATED_IDENT.findAll(content).take(4).count() >= 4) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.HIGH,
                    "疑似 JS 混淆变量名",
                    "检测到多处 _0xXXXX 形式混淆标识符"
                )
            )
        }

        // 5. 超长无空格 Base64/Hex 编码串 / 高信息熵检测（仅针对纯 ASCII 紧凑密文，彻底避免中文脚本误报）
        if (LONG_ENCODED_RUN.containsMatchIn(content)) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.HIGH,
                    "检测到超长编码/密文串",
                    "存在超过 800 字符的连续编码字符串，疑似加密或 Base64/Hex 混淆载荷"
                )
            )
        } else if (content.length >= 512) {
            val sample = content.take(4096)
            val nonAsciiCount = sample.count { it.code > 127 }
            val whitespaceCount = sample.count { it == ' ' || it == '\n' || it == '\r' || it == '\t' }
            val isAsciiCompactBlob = nonAsciiCount.toFloat() / sample.length < 0.02f &&
                whitespaceCount.toFloat() / sample.length < 0.08f
            if (isAsciiCompactBlob) {
                val entropy = shannonEntropy(sample)
                if (entropy >= 5.8) {
                    findings.add(
                        LanSecurityFinding(
                            LanRiskLevel.HIGH,
                            "疑似加密/紧凑混淆文本",
                            "纯 ASCII 紧凑密文熵值 ${"%.2f".format(entropy)} bits/char，疑似加密或强混淆载荷"
                        )
                    )
                }
            }
        }

        // 6. 大文件提醒
        if (content.length > 256 * 1024) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.MEDIUM,
                    "文件体积较大",
                    "文件约 ${content.length / 1024} KB，建议确认内容来源可信"
                )
            )
        }

        return LanFileRiskReport(file.path, findings.distinctBy { it.title })
    }

    fun scanEnv(env: LanEnvPayload): List<LanSecurityFinding> {
        val findings = mutableListOf<LanSecurityFinding>()
        val combined = "${env.name}=${env.value}"
        if (combined.contains('\n') || combined.contains(";") || combined.contains("&&") || combined.contains("$(")) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.MEDIUM,
                    "包含 Shell 特殊符号",
                    "变量值包含换行、分号或命令替换符，请核对是否为正常配置"
                )
            )
        }
        if (MALICIOUS_PATTERNS.any { it.first.containsMatchIn(env.value) }) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.HIGH,
                    "变量值含高危命令特征",
                    "检测到疑似可执行/破坏性命令，请仔细核对"
                )
            )
        }
        if (env.value.contains("-----BEGIN ") || LONG_ENCODED_RUN.containsMatchIn(env.value)) {
            findings.add(
                LanSecurityFinding(
                    LanRiskLevel.MEDIUM,
                    "疑似密钥或长密文",
                    "变量值包含证书/私钥头或超长编码字符串"
                )
            )
        }
        return findings.distinctBy { it.title }
    }

    private fun shannonEntropy(text: String): Double {
        if (text.isEmpty()) return 0.0
        val counts = HashMap<Char, Int>()
        for (c in text) counts[c] = (counts[c] ?: 0) + 1
        val len = text.length.toDouble()
        var entropy = 0.0
        for (count in counts.values) {
            val p = count / len
            entropy -= p * (ln(p) / ln(2.0))
        }
        return entropy
    }
}

/** 待用户手动确认的局域网接收条目（禁止自动写入本地库/工作区） */
sealed class LanPendingItem {
    abstract val id: String
    abstract val timeText: String
    abstract val senderIp: String
    abstract val timestampMs: Long

    data class EnvBatch(
        override val id: String,
        override val timeText: String,
        override val senderIp: String,
        val mode: String,
        val envs: List<LanEnvPayload>,
        override val timestampMs: Long = 0L
    ) : LanPendingItem()

    data class FileBatch(
        override val id: String,
        override val timeText: String,
        override val senderIp: String,
        val files: List<LanFilePayload>,
        override val timestampMs: Long = 0L
    ) : LanPendingItem()
}

data class LanReceiveRecord(
    val timeText: String,
    val senderIp: String,
    val kind: String, // "env" | "file"
    val names: List<String>,
    val mode: String,
    val imported: Int,
    val updated: Int,
    val targetLabel: String = "本地模式",
    /** 保留原始/编辑后的内存载荷，支持在「已处理」历史中再次导入到其他面板或本地模式 */
    val payload: LanPendingItem? = null,
    val timestampMs: Long = 0L
)

/** 局域网访问与测试连接日志（不记录明文变量值与配对码） */
data class LanAccessLog(
    val id: String = UUID.randomUUID().toString(),
    val timeText: String,
    val clientIp: String,
    val action: String,
    val statusCode: Int,
    val detail: String = "",
    val timestampMs: Long = 0L
)

data class LanReceiverState(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val port: Int = 9527,
    val customHost: String = "",
    val pairToken: String = "",
    val lanAddresses: List<String> = emptyList(),
    val lastError: String? = null,
    val pendingItems: List<LanPendingItem> = emptyList(),
    val recentRecords: List<LanReceiveRecord> = emptyList(),
    val accessLogs: List<LanAccessLog> = emptyList()
) {
    /** 固定优先的对外展示地址：若用户设置了固定 IP 则固定使用，否则取检测到的首个局域网 IP */
    val activeHost: String
        get() = customHost.ifBlank { lanAddresses.firstOrNull().orEmpty() }

    val activeUrl: String
        get() = if (activeHost.isNotBlank()) "http://$activeHost:$port" else ""
}

/**
 * 安全增强型局域网 HTTP 接收服务（零额外依赖）：
 * - GET  /api/ping         (Bearer Token 鉴权，返回能力列表 ["envs", "files"])
 * - POST /api/envs/import  (仅暂存到待确认队列，需用户在手机端编辑/确认后才写入 LocalEnvStore)
 * - POST /api/files/import (仅暂存到待确认队列，需用户在手机端编辑/确认后才写入工作区)
 */
object LanEnvReceiverServer {

    private const val PREFS_NAME = "panel_lan_receiver"
    private const val KEY_ENABLED = "lan_enabled"
    private const val KEY_PORT = "lan_port"
    private const val KEY_CUSTOM_HOST = "lan_custom_host"
    private const val KEY_TOKEN = "lan_pair_token"
    private const val HISTORY_FILE_NAME = "lan_receiver_history.json"
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    private const val MAX_ENVS_PER_BATCH = 100
    private const val MAX_FILES_PER_BATCH = 20
    private const val MAX_PENDING = 50
    private const val MAX_RECORDS = 50
    private const val MAX_ACCESS_LOGS = 80
    private const val MAX_AUTH_FAILS = 5
    private const val LOCKOUT_MS = 60_000L

    private val gson = Gson()
    private val workerPool = Executors.newCachedThreadPool { r ->
        Thread(r, "LanEnvWorker").apply { isDaemon = true }
    }
    private const val TAG = "LanEnvReceiverServer"
    private const val PERSIST_DEBOUNCE_MS = 300L
    // 持久化历史载荷总预算（6MB），避免多份 2MB 脚本堆积导致 JSON 加密/反序列化 OOM
    private const val MAX_PERSISTED_PAYLOAD_BYTES = 6L * 1024 * 1024
    private val persistPool = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "LanEnvPersist").apply { isDaemon = true }
    }
    @Volatile private var pendingPersistTask: ScheduledFuture<*>? = null
    private val persistLock = Any()
    private val acceptLock = Any()
    private val importLock = Any()

    @Keep
    private data class PersistedLanPending(
        val envPayload: LanPendingItem.EnvBatch? = null,
        val filePayload: LanPendingItem.FileBatch? = null
    )

    @Keep
    private data class PersistedLanRecord(
        val timeText: String = "",
        val senderIp: String = "",
        val kind: String = "env",
        val names: List<String> = emptyList(),
        val mode: String = "merge",
        val imported: Int = 0,
        val updated: Int = 0,
        val targetLabel: String = "本地模式",
        val envPayload: LanPendingItem.EnvBatch? = null,
        val filePayload: LanPendingItem.FileBatch? = null,
        val timestampMs: Long = 0L
    )

    @Keep
    private data class PersistedLanState(
        val version: Int = 2,
        val pendingItems: List<PersistedLanPending> = emptyList(),
        // 兼容 v1 拆分字段，读取时作为兜底
        val pendingEnvs: List<LanPendingItem.EnvBatch> = emptyList(),
        val pendingFiles: List<LanPendingItem.FileBatch> = emptyList(),
        val records: List<PersistedLanRecord> = emptyList(),
        val accessLogs: List<LanAccessLog> = emptyList()
    )

    fun formatDisplayTime(timestampMs: Long, fallback: String): String =
        formatLanTime(timestampMs, fallback)

    private fun formatLanTime(timestampMs: Long, fallback: String): String {
        if (timestampMs <= 0L) return fallback
        val nowCal = Calendar.getInstance()
        val targetCal = Calendar.getInstance().apply { timeInMillis = timestampMs }
        val sameDay = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR) &&
            nowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm:ss" else "MM-dd HH:mm"
        return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestampMs))
    }

    private data class AuthFailureTracker(var failCount: Int = 0, var lockedUntilMs: Long = 0L)
    private val authFailures = ConcurrentHashMap<String, AuthFailureTracker>()

    @Volatile private var appContext: Context? = null
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null

    private val _state = MutableStateFlow(LanReceiverState())
    val state: StateFlow<LanReceiverState> = _state

    private fun prefs(): SharedPreferences =
        requireNotNull(appContext) { "LanEnvReceiverServer not initialized" }
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val sp = prefs()
        var token = sp.getString(KEY_TOKEN, "").orEmpty()
        if (token.isBlank()) {
            token = generatePairToken()
            sp.edit().putString(KEY_TOKEN, token).apply()
        }
        val port = sp.getInt(KEY_PORT, 9527).coerceIn(1024, 65535)
        val enabled = sp.getBoolean(KEY_ENABLED, false)
        val detected = queryLanIpv4()
        var customHost = sp.getString(KEY_CUSTOM_HOST, "").orEmpty().trim()
        // 首次有可用局域网 IP 时自动固化，避免 IP 列表顺序抖动；用户可随时在页面手动修改或重置
        if (customHost.isBlank() && detected.isNotEmpty()) {
            customHost = detected.first()
            sp.edit().putString(KEY_CUSTOM_HOST, customHost).apply()
        }
        val persisted = loadPersistedState()
        _state.value = LanReceiverState(
            enabled = enabled,
            running = false,
            port = port,
            customHost = customHost,
            pairToken = token,
            lanAddresses = detected,
            pendingItems = persisted.first,
            recentRecords = persisted.second,
            accessLogs = persisted.third
        )
        if (enabled) startLocked()
    }

    private fun historyFile(): File? = appContext?.let { File(it.filesDir, HISTORY_FILE_NAME) }

    private fun loadPersistedState(): Triple<List<LanPendingItem>, List<LanReceiveRecord>, List<LanAccessLog>> {
        val file = historyFile() ?: return Triple(emptyList(), emptyList(), emptyList())
        if (!file.isFile) return Triple(emptyList(), emptyList(), emptyList())
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            val json = CredentialCipher.decryptOrNull(raw) ?: raw
            val parsed = gson.fromJson(json, PersistedLanState::class.java)
                ?: return Triple(emptyList(), emptyList(), emptyList())
            val orderedPending: List<LanPendingItem> = if (parsed.pendingItems.isNotEmpty()) {
                parsed.pendingItems.mapNotNull { it.envPayload ?: it.filePayload }
            } else {
                (parsed.pendingEnvs + parsed.pendingFiles).sortedByDescending { it.timestampMs }
            }
            val pending = orderedPending.take(MAX_PENDING).map { item ->
                when (item) {
                    is LanPendingItem.EnvBatch -> item.copy(timeText = formatLanTime(item.timestampMs, item.timeText))
                    is LanPendingItem.FileBatch -> item.copy(timeText = formatLanTime(item.timestampMs, item.timeText))
                }
            }
            val records = parsed.records.take(MAX_RECORDS).map { r ->
                LanReceiveRecord(
                    timeText = formatLanTime(r.timestampMs, r.timeText),
                    senderIp = r.senderIp,
                    kind = r.kind,
                    names = r.names,
                    mode = r.mode,
                    imported = r.imported,
                    updated = r.updated,
                    targetLabel = r.targetLabel,
                    payload = r.envPayload ?: r.filePayload,
                    timestampMs = r.timestampMs
                )
            }
            val logs = parsed.accessLogs.take(MAX_ACCESS_LOGS).map { l ->
                l.copy(timeText = formatLanTime(l.timestampMs, l.timeText))
            }
            Triple(pending, records, logs)
        }.onFailure { e ->
            Log.w(TAG, "加载局域网历史记录失败: ${e.message}")
        }.getOrDefault(Triple(emptyList(), emptyList(), emptyList()))
    }

    private fun schedulePersist() {
        synchronized(persistLock) {
            pendingPersistTask?.cancel(false)
            pendingPersistTask = persistPool.schedule({
                persistSnapshotNow()
            }, PERSIST_DEBOUNCE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun persistSnapshotNow() {
        val snapshot = synchronized(importLock) { _state.value }
        runCatching {
            val file = historyFile() ?: return
            var remainingPayloadBudget = MAX_PERSISTED_PAYLOAD_BYTES
            val persistedRecords = snapshot.recentRecords.map { r ->
                val payloadSize = when (val p = r.payload) {
                    is LanPendingItem.FileBatch -> p.files.sumOf { it.content.length.toLong() * 2L }
                    is LanPendingItem.EnvBatch -> p.envs.sumOf { (it.name.length + it.value.length + it.remarks.length).toLong() * 2L }
                    null -> 0L
                }
                val keepPayload = r.payload != null && payloadSize <= remainingPayloadBudget
                if (keepPayload) remainingPayloadBudget -= payloadSize
                PersistedLanRecord(
                    timeText = r.timeText,
                    senderIp = r.senderIp,
                    kind = r.kind,
                    names = r.names,
                    mode = r.mode,
                    imported = r.imported,
                    updated = r.updated,
                    targetLabel = r.targetLabel,
                    envPayload = if (keepPayload) r.payload as? LanPendingItem.EnvBatch else null,
                    filePayload = if (keepPayload) r.payload as? LanPendingItem.FileBatch else null,
                    timestampMs = r.timestampMs
                )
            }
            val persisted = PersistedLanState(
                version = 2,
                pendingItems = snapshot.pendingItems.map { item ->
                    PersistedLanPending(
                        envPayload = item as? LanPendingItem.EnvBatch,
                        filePayload = item as? LanPendingItem.FileBatch
                    )
                },
                records = persistedRecords,
                accessLogs = snapshot.accessLogs
            )
            val json = gson.toJson(persisted)
            // 优先使用 Android KeyStore AES-GCM 加密落盘，避免敏感变量/脚本明文停留磁盘
            val stored = CredentialCipher.encrypt(json)
            if (stored == null) {
                Log.w(TAG, "局域网历史记录加密失败，已跳过写入")
                synchronized(importLock) {
                    _state.value = _state.value.copy(lastError = "历史记录加密保存失败，请检查系统密钥库状态")
                }
                return
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(stored, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(stored, Charsets.UTF_8)
                tmp.delete()
            }
            synchronized(importLock) {
                val err = _state.value.lastError
                if (err != null && err.startsWith("历史记录")) {
                    _state.value = _state.value.copy(lastError = null)
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "局域网历史记录保存失败: ${e.message}")
            synchronized(importLock) {
                _state.value = _state.value.copy(lastError = "历史记录保存失败: ${e.message ?: "IO 错误"}")
            }
        }
    }

    fun refreshAddresses() {
        _state.value = _state.value.copy(lanAddresses = queryLanIpv4())
    }

    /** 手动保存固定展示 IP 与端口（IP 留空则恢复为当前检测到的首个局域网 IP） */
    fun updateEndpoint(rawHost: String, newPort: Int): Boolean {
        if (newPort !in 1024..65535) {
            _state.value = _state.value.copy(lastError = "端口范围需在 1024 ~ 65535")
            return false
        }
        val detected = queryLanIpv4()
        val cleanedHost = rawHost.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
            .substringBefore(':')
            .trim()
        if (cleanedHost.isNotEmpty() && !cleanedHost.matches(Regex("""^[A-Za-z0-9._-]+$"""))) {
            _state.value = _state.value.copy(lastError = "IP 或主机名格式不合法")
            return false
        }
        val finalHost = cleanedHost.ifBlank { detected.firstOrNull().orEmpty() }
        val portChanged = newPort != _state.value.port
        prefs().edit()
            .putString(KEY_CUSTOM_HOST, finalHost)
            .putInt(KEY_PORT, newPort)
            .apply()
        _state.value = _state.value.copy(
            customHost = finalHost,
            port = newPort,
            lanAddresses = detected,
            lastError = null
        )
        if (portChanged) {
            val wasRunning = _state.value.enabled
            stopLocked()
            if (wasRunning) startLocked()
        }
        return true
    }

    fun clearAccessLogs() {
        synchronized(importLock) {
            _state.value = _state.value.copy(accessLogs = emptyList())
        }
        schedulePersist()
    }

    private fun recordAccess(clientIp: String, action: String, statusCode: Int, detail: String = "") {
        val nowMs = System.currentTimeMillis()
        val timeText = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(nowMs))
        val entry = LanAccessLog(
            timeText = timeText,
            clientIp = clientIp,
            action = action,
            statusCode = statusCode,
            detail = detail,
            timestampMs = nowMs
        )
        synchronized(importLock) {
            _state.value = _state.value.copy(
                accessLogs = (listOf(entry) + _state.value.accessLogs).take(MAX_ACCESS_LOGS)
            )
        }
        schedulePersist()
    }

    fun setEnabled(enable: Boolean) {
        prefs().edit().putBoolean(KEY_ENABLED, enable).apply()
        _state.value = _state.value.copy(enabled = enable, lastError = null, lanAddresses = queryLanIpv4())
        if (enable) startLocked() else stopLocked()
    }

    fun updatePort(newPort: Int): Boolean {
        if (newPort !in 1024..65535) {
            _state.value = _state.value.copy(lastError = "端口范围需在 1024 ~ 65535")
            return false
        }
        prefs().edit().putInt(KEY_PORT, newPort).apply()
        val wasRunning = _state.value.enabled
        stopLocked()
        _state.value = _state.value.copy(port = newPort, lastError = null, lanAddresses = queryLanIpv4())
        if (wasRunning) startLocked()
        return true
    }

    fun regenerateToken(): String {
        val next = generatePairToken()
        prefs().edit().putString(KEY_TOKEN, next).apply()
        authFailures.clear()
        _state.value = _state.value.copy(pairToken = next)
        return next
    }

    fun clearRecords() {
        synchronized(importLock) {
            _state.value = _state.value.copy(recentRecords = emptyList())
        }
        schedulePersist()
    }

    fun dismissPending(id: String) {
        synchronized(importLock) {
            _state.value = _state.value.copy(
                pendingItems = _state.value.pendingItems.filterNot { it.id == id }
            )
        }
        schedulePersist()
    }

    fun clearPending() {
        synchronized(importLock) {
            _state.value = _state.value.copy(pendingItems = emptyList())
        }
        schedulePersist()
    }

    /** 将待处理条目标记为已手动写入（用于远程面板导入成功后归档记录，并保留载荷以便再次导入到其他目标） */
    fun markPendingProcessed(
        id: String,
        kind: String,
        names: List<String>,
        mode: String,
        imported: Int,
        updated: Int,
        targetLabel: String,
        savedPayload: LanPendingItem? = null
    ) {
        synchronized(importLock) {
            val item = _state.value.pendingItems.firstOrNull { it.id == id } ?: return
            val record = LanReceiveRecord(
                timeText = item.timeText,
                senderIp = item.senderIp,
                kind = kind,
                names = names,
                mode = mode,
                imported = imported,
                updated = updated,
                targetLabel = targetLabel,
                payload = savedPayload ?: item,
                timestampMs = item.timestampMs
            )
            _state.value = _state.value.copy(
                pendingItems = _state.value.pendingItems.filterNot { it.id == id },
                recentRecords = (listOf(record) + _state.value.recentRecords).take(MAX_RECORDS)
            )
        }
        schedulePersist()
    }

    /** 将历史记录重新加入待确认队列，方便导入到其他面板或本地模式 */
    fun requeueFromHistory(record: LanReceiveRecord): Boolean {
        val original = record.payload ?: return false
        val newId = UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()
        val nowText = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(nowMs))
        val cloned = when (original) {
            is LanPendingItem.EnvBatch -> original.copy(id = newId, timeText = nowText, timestampMs = nowMs)
            is LanPendingItem.FileBatch -> original.copy(id = newId, timeText = nowText, timestampMs = nowMs)
        }
        enqueuePending(cloned)
        return true
    }

    /** 手动确认导入待处理环境变量批次（支持传入编辑后的列表与覆盖/合并模式，原子防重提交） */
    fun approvePendingEnv(
        id: String,
        modeOverride: String? = null,
        editedEnvs: List<LanEnvPayload>? = null
    ): Result<Pair<Int, Int>> = runCatching {
        synchronized(importLock) {
            val item = _state.value.pendingItems.filterIsInstance<LanPendingItem.EnvBatch>()
                .firstOrNull { it.id == id } ?: error("待处理条目不存在或已处理")
            val effectiveMode = if ((modeOverride ?: item.mode) == "overwrite") "overwrite" else "merge"
            val targetEnvs = (editedEnvs ?: item.envs).filter { it.name.trim().isNotBlank() }
            if (targetEnvs.isEmpty()) error("没有可导入的有效环境变量")
            val (imported, updated, names) = applyEnvImportLocked(LanImportRequest(mode = effectiveMode, envs = targetEnvs))
            val record = LanReceiveRecord(
                timeText = item.timeText,
                senderIp = item.senderIp,
                kind = "env",
                names = names,
                mode = effectiveMode,
                imported = imported,
                updated = updated,
                targetLabel = "本地模式",
                payload = item.copy(mode = effectiveMode, envs = targetEnvs),
                timestampMs = item.timestampMs
            )
            _state.value = _state.value.copy(
                pendingItems = _state.value.pendingItems.filterNot { it.id == id },
                recentRecords = (listOf(record) + _state.value.recentRecords).take(MAX_RECORDS)
            )
            schedulePersist()
            imported to updated
        }
    }

    /** 手动确认写入待处理工作区文件批次（支持传入编辑后的路径与内容，原子防重提交） */
    fun approvePendingFiles(
        id: String,
        overwriteExisting: Boolean,
        editedFiles: List<LanFilePayload>? = null,
        saveFile: (path: String, content: String, overwrite: Boolean) -> Result<String>
    ): Result<List<String>> = runCatching {
        synchronized(importLock) {
            val item = _state.value.pendingItems.filterIsInstance<LanPendingItem.FileBatch>()
                .firstOrNull { it.id == id } ?: error("待处理条目不存在或已处理")
            val targetFiles = editedFiles ?: item.files
            if (targetFiles.isEmpty()) error("没有可保存的文件")
            val sanitizedFiles = targetFiles.map { f ->
                val cleanPath = sanitizeRelativePath(f.path) ?: error("文件路径不合法: ${f.path}")
                f.copy(path = cleanPath)
            }
            val savedPaths = mutableListOf<String>()
            for (file in sanitizedFiles) {
                val savedPath = saveFile(file.path, file.content, overwriteExisting).getOrThrow()
                savedPaths.add(savedPath)
            }
            val record = LanReceiveRecord(
                timeText = item.timeText,
                senderIp = item.senderIp,
                kind = "file",
                names = savedPaths,
                mode = if (overwriteExisting) "overwrite" else "copy",
                imported = savedPaths.size,
                updated = 0,
                targetLabel = "本地模式",
                payload = item.copy(files = sanitizedFiles),
                timestampMs = item.timestampMs
            )
            _state.value = _state.value.copy(
                pendingItems = _state.value.pendingItems.filterNot { it.id == id },
                recentRecords = (listOf(record) + _state.value.recentRecords).take(MAX_RECORDS)
            )
            schedulePersist()
            savedPaths
        }
    }

    fun sanitizeRelativePath(raw: String): String? {
        if (raw.isBlank() || raw.contains('\u0000')) return null
        val unified = raw.replace('\\', '/').trim()
        if (unified.startsWith("/") || unified.contains(":")) return null
        val segments = unified.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        if (segments.any { it == "." || it == ".." || it.any { ch -> ch.code < 32 } }) return null
        return segments.joinToString("/")
    }

    private fun generatePairToken(): String = Random.nextInt(100000, 999999).toString()

    private fun startLocked() {
        synchronized(acceptLock) {
            if (serverSocket != null && !serverSocket!!.isClosed) return
            val port = _state.value.port
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
                serverSocket = ss
                _state.value = _state.value.copy(running = true, lastError = null, lanAddresses = queryLanIpv4())
                val t = Thread({
                    while (!ss.isClosed) {
                        try {
                            val sock = ss.accept()
                            workerPool.execute { handleClient(sock) }
                        } catch (_: Exception) {
                            break
                        }
                    }
                    _state.value = _state.value.copy(running = false)
                }, "LanEnvAccept")
                t.isDaemon = true
                acceptThread = t
                t.start()
            } catch (e: Exception) {
                serverSocket = null
                _state.value = _state.value.copy(running = false, lastError = "监听端口 $port 失败: ${e.message}")
            }
        }
    }

    private fun stopLocked() = synchronized(acceptLock) {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread = null
        _state.value = _state.value.copy(running = false)
    }

    private fun isAllowedLanAddress(addr: InetAddress?): Boolean {
        if (addr == null) return false
        return addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isLoopbackAddress
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = 10_000
                val remoteAddr = s.inetAddress
                val senderIp = remoteAddr?.hostAddress ?: "unknown"
                val output = s.getOutputStream()

                if (!isAllowedLanAddress(remoteAddr)) {
                    recordAccess(senderIp, "已拦截", 403, "非局域网来源 IP")
                    writeJson(output, 403, """{"code":403,"msg":"仅允许局域网内网来源访问"}""")
                    return
                }

                val now = System.currentTimeMillis()
                val tracker = authFailures[senderIp]
                if (tracker != null && tracker.lockedUntilMs > now) {
                    recordAccess(senderIp, "已锁定", 429, "错误次数过多，临时锁定中")
                    writeJson(output, 429, """{"code":429,"msg":"配对码错误次数过多，请 1 分钟后重试"}""")
                    return
                }

                val input = BufferedInputStream(s.getInputStream())
                val requestLine = readLineAscii(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    recordAccess(senderIp, "异常请求", 400, "请求行格式错误")
                    writeJson(output, 400, """{"code":400,"msg":"Bad Request"}""")
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                val path = parts[1].substringBefore('?')

                val headers = mutableMapOf<String, String>()
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
                    }
                }

                // 处理浏览器 CORS 预检请求（支持电脑端本地 HTML 工具直连局域网接口）
                if (method == "OPTIONS") {
                    recordAccess(senderIp, "浏览器预检", 204, path)
                    writeCorsPreflight(output)
                    return
                }

                // 常量时间校验 Bearer Token + 失败限流
                val expected = _state.value.pairToken
                val auth = headers["authorization"].orEmpty()
                val provided = if (auth.startsWith("Bearer ", ignoreCase = true)) {
                    auth.substring(7).trim()
                } else ""
                val tokenValid = expected.isNotBlank() &&
                    MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), provided.toByteArray(Charsets.UTF_8))
                if (!tokenValid) {
                    val entry = authFailures.computeIfAbsent(senderIp) { AuthFailureTracker() }
                    synchronized(entry) {
                        entry.failCount++
                        if (entry.failCount >= MAX_AUTH_FAILS) {
                            entry.lockedUntilMs = now + LOCKOUT_MS
                            entry.failCount = 0
                        }
                    }
                    recordAccess(senderIp, "鉴权失败", 401, "配对码错误 ($path)")
                    writeJson(output, 401, """{"code":401,"msg":"配对码错误"}""")
                    return
                }
                authFailures.remove(senderIp)

                when {
                    method == "GET" && path == "/api/ping" -> {
                        recordAccess(senderIp, "测试连接", 200, "在线检测通过")
                        writeJson(output, 200, """{"code":200,"msg":"烛龙局域网接收在线","capabilities":["envs","files"]}""")
                    }
                    method == "POST" && path == "/api/envs/import" -> {
                        val bodyText = readValidatedBody(input, headers, output) ?: return
                        val req = runCatching { gson.fromJson(bodyText, LanImportRequest::class.java) }.getOrNull()
                        val validEnvs = req?.envs.orEmpty().filter { it.name.trim().isNotBlank() }
                        if (validEnvs.isEmpty()) {
                            writeJson(output, 400, """{"code":400,"msg":"未包含有效环境变量"}""")
                            return
                        }
                        if (validEnvs.size > MAX_ENVS_PER_BATCH) {
                            writeJson(output, 400, """{"code":400,"msg":"单次最多推送 $MAX_ENVS_PER_BATCH 个变量"}""")
                            return
                        }
                        val trimmed = validEnvs.map { it.copy(name = it.name.trim()) }
                        val highRiskCount = trimmed.count { env ->
                            LanFileSecurityScanner.scanEnv(env).any { it.level == LanRiskLevel.HIGH }
                        }
                        val timeText = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                        enqueuePending(
                            LanPendingItem.EnvBatch(
                                id = UUID.randomUUID().toString(),
                                timeText = timeText,
                                senderIp = senderIp,
                                mode = if (req?.mode == "overwrite") "overwrite" else "merge",
                                envs = trimmed,
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                        recordAccess(
                            senderIp,
                            "推送变量",
                            200,
                            "${trimmed.size} 条" + if (highRiskCount > 0) " · 含 $highRiskCount 高危" else ""
                        )
                        writeJson(
                            output,
                            200,
                            gson.toJson(mapOf(
                                "code" to 200,
                                "msg" to "已进入待确认队列，请在烛龙手机端编辑或确认导入",
                                "pendingCount" to trimmed.size,
                                "highRiskCount" to highRiskCount
                            ))
                        )
                    }
                    method == "POST" && path == "/api/files/import" -> {
                        val bodyText = readValidatedBody(input, headers, output) ?: return
                        val req = runCatching { gson.fromJson(bodyText, LanFileImportRequest::class.java) }.getOrNull()
                        val rawFiles = req?.files.orEmpty()
                        if (rawFiles.isEmpty()) {
                            writeJson(output, 400, """{"code":400,"msg":"未包含有效文件"}""")
                            return
                        }
                        if (rawFiles.size > MAX_FILES_PER_BATCH) {
                            writeJson(output, 400, """{"code":400,"msg":"单次最多推送 $MAX_FILES_PER_BATCH 个文件"}""")
                            return
                        }
                        val sanitized = mutableListOf<LanFilePayload>()
                        for (file in rawFiles) {
                            val cleanPath = sanitizeRelativePath(file.path)
                            if (cleanPath == null) {
                                writeJson(output, 400, """{"code":400,"msg":"存在非法文件路径: ${file.path.take(40)}"}""")
                                return
                            }
                            sanitized.add(file.copy(path = cleanPath))
                        }
                        val highRiskCount = sanitized.count { f ->
                            LanFileSecurityScanner.scanFile(f).maxLevel == LanRiskLevel.HIGH
                        }
                        val timeText = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                        enqueuePending(
                            LanPendingItem.FileBatch(
                                id = UUID.randomUUID().toString(),
                                timeText = timeText,
                                senderIp = senderIp,
                                files = sanitized,
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                        recordAccess(
                            senderIp,
                            "推送文件",
                            200,
                            "${sanitized.size} 个" + if (highRiskCount > 0) " · 含 $highRiskCount 高危" else ""
                        )
                        writeJson(
                            output,
                            200,
                            gson.toJson(mapOf(
                                "code" to 200,
                                "msg" to "文件已进入待确认队列，请在烛龙手机端审查并手动确认保存",
                                "pendingCount" to sanitized.size,
                                "highRiskCount" to highRiskCount
                            ))
                        )
                    }
                    else -> writeJson(output, 404, """{"code":404,"msg":"Not Found"}""")
                }
            }
        }
    }

    private fun readValidatedBody(
        input: BufferedInputStream,
        headers: Map<String, String>,
        output: OutputStream
    ): String? {
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength <= 0 || contentLength > MAX_BODY_BYTES) {
            writeJson(output, 400, """{"code":400,"msg":"请求体长度无效或超出 2MB 上限"}""")
            return null
        }
        val bodyBytes = readExactBytesOrNull(input, contentLength)
        if (bodyBytes == null) {
            writeJson(output, 400, """{"code":400,"msg":"请求体传输不完整"}""")
            return null
        }
        return String(bodyBytes, Charsets.UTF_8)
    }

    private fun enqueuePending(item: LanPendingItem) {
        synchronized(importLock) {
            _state.value = _state.value.copy(
                pendingItems = (listOf(item) + _state.value.pendingItems).take(MAX_PENDING)
            )
        }
        schedulePersist()
    }

    private fun applyEnvImportLocked(req: LanImportRequest): Triple<Int, Int, List<String>> {
        val ctx = requireNotNull(appContext)
        val store = LocalEnvStore(ctx)
        val existing = store.list().toMutableList()
        val isMerge = req.mode != "overwrite"
        var imported = 0
        var updated = 0
        val names = mutableListOf<String>()

        for (item in req.envs) {
            val cleanName = item.name.trim()
            if (cleanName.isBlank()) continue
            names.add(cleanName)
            val matchIdx = existing.indexOfFirst { it.name == cleanName }
            if (matchIdx >= 0) {
                val match = existing[matchIdx]
                val mergedValue = if (isMerge) {
                    if (item.value.isBlank()) {
                        match.value
                    } else {
                        val parts = match.value.split("@").filter { it.isNotBlank() }
                        if (parts.contains(item.value)) match.value
                        else (parts + item.value).joinToString("@")
                    }
                } else {
                    item.value
                }
                val saved = store.save(
                    match.copy(
                        value = mergedValue,
                        remarks = item.remarks.ifBlank { match.remarks },
                        enabled = item.enabled
                    )
                )
                existing[matchIdx] = saved
                updated++
            } else {
                val saved = store.save(
                    LocalEnvEntry(
                        id = UUID.randomUUID().toString(),
                        name = cleanName,
                        value = item.value,
                        remarks = item.remarks,
                        enabled = item.enabled,
                        secret = false
                    )
                )
                existing.add(saved)
                imported++
            }
        }
        return Triple(imported, updated, names)
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buf.size() == 0) null else buf.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) return null
        }
        return buf.toString("ISO-8859-1")
    }

    private fun readExactBytesOrNull(input: BufferedInputStream, length: Int): ByteArray? {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(out, offset, length - offset)
            if (read <= 0) return null
            offset += read
        }
        return out
    }

    private fun writeCorsPreflight(output: OutputStream) {
        val header = "HTTP/1.1 204 No Content\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n" +
            "Access-Control-Allow-Headers: Authorization, Content-Type\r\n" +
            "Access-Control-Allow-Private-Network: true\r\n" +
            "Access-Control-Max-Age: 600\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.flush()
    }

    private fun writeJson(output: OutputStream, status: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            else -> "OK"
        }
        val header = "HTTP/1.1 $status $reason\r\n" +
            "Content-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Private-Network: true\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
    }

    private fun queryLanIpv4(): List<String> {
        return try {
            val preferred = mutableListOf<String>()
            val fallback = mutableListOf<String>()
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val ifaceName = iface.name.orEmpty().lowercase(Locale.US)
                val isLanIface = ifaceName.startsWith("wlan") || ifaceName.startsWith("ap") || ifaceName.startsWith("eth")
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isLanIface && addr.isSiteLocalAddress) {
                            preferred.add(ip)
                        } else if (addr.isSiteLocalAddress) {
                            fallback.add(ip)
                        }
                    }
                }
            }
            (preferred + fallback).distinct()
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
