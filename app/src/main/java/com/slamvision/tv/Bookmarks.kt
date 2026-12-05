package com.slamvision.tv

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * On Demand resume points, saved on the TV:
 * { tapeKey: { "e": elapsedSec, "t": savedEpochSec, "tape": {…} } }. Newest [MAX] kept.
 * The tape itself is stored too so "Continue watching" works without hitting the server.
 */
class Bookmarks(private val prefs: SharedPreferences) {
    private val all: JSONObject = runCatching { JSONObject(prefs.getString(KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    /** Seconds into the whole tape, 0 if none. */
    fun get(key: String): Int = all.optJSONObject(key)?.optInt("e", 0) ?: 0

    fun set(tape: Tape, elapsedSec: Int) {
        if (tape.key.isBlank()) return
        // Finished (or barely started): forget it so it leaves Continue watching.
        val nearEnd = tape.durationSec > 0 && elapsedSec >= tape.durationSec - 60
        if (elapsedSec < 10 || nearEnd) {
            all.remove(tape.key)
        } else {
            all.put(tape.key, JSONObject().put("e", elapsedSec).put("t", System.currentTimeMillis() / 1000)
                .put("tape", Api.tapeToJson(tape)))
        }
        while (all.length() > MAX) {
            var oldestKey: String? = null
            var oldest = Long.MAX_VALUE
            all.keys().forEach { k ->
                val t = all.optJSONObject(k)?.optLong("t", 0) ?: 0
                if (t < oldest) { oldest = t; oldestKey = k }
            }
            oldestKey?.let { all.remove(it) } ?: break
        }
        prefs.edit().putString(KEY, all.toString()).apply()
    }

    /** Tapes with a resume point, most recently watched first. */
    fun continueWatching(): List<Tape> {
        val list = ArrayList<Pair<Long, Tape>>()
        all.keys().forEach { k ->
            val o = all.optJSONObject(k) ?: return@forEach
            val tape = o.optJSONObject("tape")?.let { runCatching { Api.parseTape(it) }.getOrNull() } ?: return@forEach
            list.add(o.optLong("t", 0) to tape)
        }
        return list.sortedByDescending { it.first }.map { it.second }
    }

    companion object {
        private const val KEY = "od_bookmarks"
        private const val MAX = 100
    }
}
