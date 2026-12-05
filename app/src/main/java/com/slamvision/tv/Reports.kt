package com.slamvision.tv

import android.content.SharedPreferences
import org.json.JSONArray

/** Once-per-tape-per-device flags for "Wrong channel?" reports. */
class Reports(private val prefs: SharedPreferences) {
    fun key(channelId: String, identifier: String) = "$channelId|$identifier"

    fun already(key: String): Boolean = load().contains(key)

    fun mark(key: String) {
        val list = load()
        if (list.contains(key)) return
        list.add(key)
        while (list.size > MAX) list.removeAt(0)
        prefs.edit().putString(PREF, JSONArray(list).toString()).apply()
    }

    private fun load(): MutableList<String> {
        val raw = prefs.getString(PREF, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }.toMutableList()
    }

    companion object {
        private const val PREF = "sv_wrong_channel_flags"
        private const val MAX = 200
    }
}
