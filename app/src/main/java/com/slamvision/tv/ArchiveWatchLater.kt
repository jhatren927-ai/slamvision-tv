package com.slamvision.tv

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Archive.org search results saved on this TV ("Watch later"), newest first, at most [MAX].
 * Only what's needed to show the card again; the title is re-read from the site when it's opened.
 */
class ArchiveWatchLater(private val prefs: SharedPreferences) {
    private var items: MutableList<ArchiveHit> = load()

    private fun load(): MutableList<ArchiveHit> {
        val arr = runCatching { JSONArray(prefs.getString(KEY, "[]") ?: "[]") }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::fromJson) }.toMutableList()
    }

    fun all(): List<ArchiveHit> = items.toList()
    fun count(): Int = items.size
    fun has(id: String): Boolean = items.any { it.id == id }

    /** Saves or removes it; true = it's saved now. */
    fun toggle(hit: ArchiveHit): Boolean {
        val saved = if (has(hit.id)) {
            items.removeAll { it.id == hit.id }; false
        } else {
            items.add(0, hit.copy(synopsis = ""))
            while (items.size > MAX) items.removeAt(items.lastIndex)
            true
        }
        prefs.edit().putString(KEY, JSONArray(items.map(::toJson)).toString()).apply()
        return saved
    }

    companion object {
        private const val KEY = "archive_watch_later"
        const val MAX = 50

        fun toJson(h: ArchiveHit): JSONObject = JSONObject()
            .put("archive_id", h.id).put("title", h.title).put("year", h.year ?: JSONObject.NULL)
            .put("poster", h.poster).put("duration_sec", h.durationSec).put("playable", h.playable)
            .put("episode_count", h.episodeCount).put("airs", h.airsOn)

        fun fromJson(o: JSONObject): ArchiveHit? {
            val id = o.optString("archive_id", "").ifBlank { return null }
            return ArchiveHit(
                id = id,
                title = o.optString("title", id),
                year = if (o.isNull("year")) null else o.optInt("year").takeIf { it > 0 },
                poster = o.optString("poster", "https://archive.org/services/img/$id"),
                durationSec = o.optDouble("duration_sec", 0.0).let { if (it.isNaN()) 0.0 else it },
                synopsis = "",
                playable = o.optBoolean("playable", true),
                episodeCount = o.optInt("episode_count", 0),
                airsOn = o.optString("airs", ""),
            )
        }
    }
}
