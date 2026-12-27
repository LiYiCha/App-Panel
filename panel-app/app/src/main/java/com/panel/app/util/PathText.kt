package com.panel.app.util

/**
 * 路径过长时保留开头与文件名，中间用省略号。
 * 直接尾部省略会把文件名截掉，工作区层级深时反而认不出是哪个脚本。
 */
fun middleEllipsize(text: String, maxChars: Int = 42): String {
    if (text.length <= maxChars) return text
    val name = text.substringAfterLast('/')
    if (name.length + 3 >= maxChars) {
        return "…/" + name.takeLast((maxChars - 2).coerceAtLeast(6))
    }
    val keep = (maxChars - name.length - 2).coerceAtLeast(3)
    return text.take(keep) + "…/" + name
}

/** 相对时间：刚刚 / 12 分钟前 / 3 小时前 / MM-dd HH:mm */
fun formatRelativeTime(timeMs: Long, now: Long = System.currentTimeMillis()): String {
    if (timeMs <= 0L) return "从未运行"
    val diff = now - timeMs
    return when {
        diff < 60_000L -> "刚刚"
        diff < 3_600_000L -> "${diff / 60_000L} 分钟前"
        diff < 86_400_000L -> "${diff / 3_600_000L} 小时前"
        diff < 7 * 86_400_000L -> "${diff / 86_400_000L} 天前"
        else -> java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(timeMs))
    }
}
