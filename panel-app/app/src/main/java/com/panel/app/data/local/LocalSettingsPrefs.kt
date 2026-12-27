package com.panel.app.data.local

import android.content.Context
import org.json.JSONArray

/**
 * 本地设置页的个性化状态：
 * - 收藏置顶：常用设置项排到页面顶部「常用」分组；
 * - 分组折叠：记住每个分组的展开/收起状态，缩短页面。
 */
object LocalSettingsPrefs {

    private const val PREFS = "local_settings_prefs"
    private const val KEY_FAVORITES = "favorite_keys"
    private const val KEY_COLLAPSED = "collapsed_groups"

    /** 默认折叠：只展开常用与本地设置，其余收起 */
    private val DEFAULT_COLLAPSED = setOf("app", "data", "mode", "about")

    fun favorites(context: Context): List<String> =
        readArray(context, KEY_FAVORITES)

    fun toggleFavorite(context: Context, key: String): List<String> {
        val current = favorites(context).toMutableList()
        if (!current.remove(key)) current.add(key)
        writeArray(context, KEY_FAVORITES, current)
        return current
    }

    fun collapsedGroups(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_COLLAPSED)) return DEFAULT_COLLAPSED
        return readArray(context, KEY_COLLAPSED).toSet()
    }

    fun toggleGroup(context: Context, key: String): Set<String> {
        val current = collapsedGroups(context).toMutableSet()
        if (!current.remove(key)) current.add(key)
        writeArray(context, KEY_COLLAPSED, current.toList())
        return current
    }

    private fun readArray(context: Context, key: String): List<String> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }.getOrDefault(emptyList())
    }

    private fun writeArray(context: Context, key: String, values: List<String>) {
        val arr = JSONArray()
        values.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, arr.toString())
            .apply()
    }
}
