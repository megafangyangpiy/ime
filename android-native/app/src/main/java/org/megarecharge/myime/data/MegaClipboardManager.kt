package org.megarecharge.myime.data

import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * megaMyIME 原生剪贴板历史管理器（本地保存、支持置顶与删除）。
 */
class MegaClipboardManager(context: Context) {
    data class ClipItem(val text: String, val pinned: Boolean, val timestamp: Long)

    private val prefs = context.applicationContext.getSharedPreferences("megamyime_clips", Context.MODE_PRIVATE)
    private val sysClipboard = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val items = mutableListOf<ClipItem>()

    init {
        load()
        sysClipboard?.addPrimaryClipChangedListener {
            val txt = sysClipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
            if (!txt.isNullOrEmpty() && txt.length <= 2000) {
                add(txt)
            }
        }
    }

    @Synchronized
    fun getAll(): List<ClipItem> = items.sortedWith(compareByDescending<ClipItem> { it.pinned }.thenByDescending { it.timestamp })

    @Synchronized
    fun add(text: String) {
        val existing = items.firstOrNull { it.text == text }
        items.removeAll { it.text == text }
        items.add(0, ClipItem(text, existing?.pinned ?: false, System.currentTimeMillis()))
        while (items.size > 40) {
            val idx = items.indexOfLast { !it.pinned }
            if (idx >= 0) items.removeAt(idx) else break
        }
        save()
    }

    @Synchronized
    fun togglePin(text: String) {
        val idx = items.indexOfFirst { it.text == text }
        if (idx >= 0) {
            val cur = items[idx]
            items[idx] = cur.copy(pinned = !cur.pinned)
            save()
        }
    }

    @Synchronized
    fun delete(text: String) {
        items.removeAll { it.text == text }
        save()
    }

    @Synchronized
    fun clearUnpinned() {
        items.removeAll { !it.pinned }
        save()
    }

    private fun load() {
        val raw = prefs.getString("items", "[]") ?: "[]"
        runCatching {
            val arr = JSONArray(raw)
            items.clear()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                items += ClipItem(o.getString("t"), o.optBoolean("p", false), o.optLong("ts", 0L))
            }
        }
    }

    private fun save() {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().apply { put("t", it.text); put("p", it.pinned); put("ts", it.timestamp) })
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }
}
