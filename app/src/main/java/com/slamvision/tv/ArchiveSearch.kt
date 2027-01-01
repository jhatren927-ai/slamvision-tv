package com.slamvision.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * Search Archive.org & Watch: the site's public, watch-only API
 *   GET /api/archive/search?q=&page=&wrestling=1  -> { results: [...], page, more }
 *   GET /api/archive/item/{id}                     -> one title with video_url / video_url_hq / episodes
 * Nothing here adds anything to a channel.
 */
data class ArchiveHit(
    val id: String,
    val title: String,
    val year: Int?,
    val poster: String,
    val durationSec: Double,
    val synopsis: String,
    val playable: Boolean,
    val episodeCount: Int,
    /** "CH 126" when this upload already airs on a SlamVision channel, else "". */
    val airsOn: String,
)

data class ArchiveEpisode(
    val id: String,
    val title: String,
    val season: Int?,
    val episode: Int?,
    val durationSec: Double,
    val videoUrl: String,
    val videoUrlHq: String,
)

data class ArchiveItem(val hit: ArchiveHit, val videoUrl: String, val videoUrlHq: String, val episodes: List<ArchiveEpisode>)

/** [qUsed]: with broaden=1 ("find another copy"), the shorter search that actually found something. */
data class ArchivePage(val results: List<ArchiveHit>, val page: Int, val more: Boolean, val qUsed: String? = null)

data class ArchiveSeason(val label: String, val season: Int, val episodes: List<ArchiveEpisode>)

/** A message that is safe to show on screen as-is. */
class ArchiveError(message: String) : Exception(message)

object ArchiveApi {
    const val NOT_ANSWERING = "Archive.org isn't answering, try again"
    /** Starter searches; the site's /api/archive/shortcuts list replaces these when it answers. */
    val DEFAULT_SHORTCUTS = listOf("WCW Nitro", "1985 wrestling", "Hulk Hogan", "Memphis wrestling", "ECW")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun searchUrl(base: String, q: String, page: Int, broaden: Boolean = false) =
        "$base/api/archive/search?wrestling=1&page=$page&q=${enc(q.trim())}" + if (broaden) "&broaden=1" else ""

    fun itemUrl(base: String, id: String) = "$base/api/archive/item/${enc(id)}"

    fun search(q: String, page: Int, broaden: Boolean = false): ArchivePage = parsePage(get(searchUrl(Api.BASE, q, page, broaden)))

    fun item(id: String): ArchiveItem = parseItem(get(itemUrl(Api.BASE, id)))

    fun shortcuts(): List<String> = parseShortcuts(get("${Api.BASE}/api/archive/shortcuts"))

    fun parseShortcuts(text: String): List<String> {
        val arr = JSONObject(text).optJSONArray("shortcuts") ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it, "").trim() }.filter { it.isNotEmpty() }.take(8)
    }

    /** One try with a long wait: the site already waits up to 20 s on Archive.org. */
    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 25_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", Api.USER_AGENT)
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Accept-Encoding", "gzip")
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
            val text = if (stream != null) Api.readBody(c.contentEncoding, stream) else ""
            if (code in 200..299) return text
            throw ArchiveError(errorMessage(code, text))
        } catch (e: ArchiveError) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw ArchiveError(NOT_ANSWERING)
        } catch (e: IOException) {
            throw ArchiveError("Can't reach SlamVision. Check your internet.")
        } finally {
            c.disconnect()
        }
    }

    fun errorMessage(code: Int, body: String): String {
        val detail = runCatching { JSONObject(body).optString("detail", "") }.getOrDefault("")
        if (detail.isNotBlank()) return detail
        return when (code) {
            429 -> "Too many searches, wait a minute and try again"
            502, 503, 504 -> NOT_ANSWERING
            404 -> "Archive.org has no such item"
            else -> "Search failed (HTTP $code)"
        }
    }

    private fun JSONObject.s(name: String): String = if (isNull(name)) "" else optString(name, "")
    private fun JSONObject.d(name: String): Double = optDouble(name, 0.0).let { if (it.isNaN() || it < 0) 0.0 else it }
    private fun JSONObject.i(name: String): Int? = if (isNull(name) || !has(name)) null else optInt(name).takeIf { it > 0 }

    /** "CH 126 New Japan Pro-Wrestling" -> "CH 126". */
    fun airsTag(airsOn: String): String {
        val p = airsOn.trim().split(" ")
        return if (p.size >= 2 && p[0] == "CH") "CH ${p[1]}" else ""
    }

    fun parseHit(o: JSONObject): ArchiveHit? {
        val id = o.s("archive_id").ifBlank { return null }
        return ArchiveHit(
            id = id,
            title = o.s("title").ifBlank { id },
            year = o.i("year"),
            poster = o.s("poster").ifBlank { "https://archive.org/services/img/$id" },
            durationSec = o.d("duration_sec"),
            synopsis = o.s("synopsis"),
            playable = o.optBoolean("playable", false),
            episodeCount = o.optInt("episode_count", 0),
            airsOn = airsTag(o.s("airs_on")),
        )
    }

    fun parsePage(text: String): ArchivePage {
        val o = JSONObject(text)
        val arr = o.optJSONArray("results") ?: JSONArray()
        val hits = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseHit) }
        val used = if (o.isNull("q_used")) "" else o.optString("q_used")
        return ArchivePage(hits, o.optInt("page", 1), o.optBoolean("more", false), used.ifBlank { null })
    }

    fun parseItem(text: String): ArchiveItem {
        val o = JSONObject(text)
        val hit = parseHit(o) ?: throw ArchiveError("Archive.org has no such item")
        val arr = o.optJSONArray("episodes") ?: JSONArray()
        val eps = (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = e.s("video_url").ifBlank { return@mapNotNull null }
            ArchiveEpisode(e.s("id"), e.s("title").ifBlank { "Episode ${i + 1}" }, e.i("season"), e.i("episode"),
                e.d("duration_sec"), url, e.s("video_url_hq").ifBlank { url })
        }
        val url = o.s("video_url")
        return ArchiveItem(hit, url, o.s("video_url_hq").ifBlank { url }, eps)
    }

    /**
     * Episodes by season, numbered seasons first in order, then the ones without a season.
     * Inside a season the site's natural order (S01E01, S01E02 …) is kept. A single video -> no seasons.
     */
    fun seasons(eps: List<ArchiveEpisode>): List<ArchiveSeason> {
        if (eps.size < 2) return emptyList()
        val groups = LinkedHashMap<Int, MutableList<ArchiveEpisode>>()
        eps.forEach { groups.getOrPut(it.season ?: 0) { ArrayList() }.add(it) }
        val numbered = groups.keys.filter { it > 0 }.sorted()
        val order = numbered + groups.keys.filter { it <= 0 }
        return order.map { s -> ArchiveSeason(if (s > 0) "SEASON $s" else "EPISODES", s, groups.getValue(s)) }
    }

    /** As an On Demand tape, so it plays (and resumes) like any other tape. No channel: never reported. */
    fun asTape(item: ArchiveItem, ep: ArchiveEpisode?): Tape {
        val h = item.hit
        val url = ep?.videoUrl ?: item.videoUrl
        val dur = ep?.durationSec ?: h.durationSec
        return Tape(
            key = "ia:${h.id}" + (ep?.let { "#${it.id}" } ?: ""),
            channelId = "",
            identifier = "",
            title = h.title,
            episode = ep?.title ?: "Archive.org",
            year = h.year?.toString() ?: "",
            durationSec = dur,
            parts = if (url.isBlank()) emptyList() else listOf(TapePart(url, dur, ep?.title ?: h.title)),
            wrestlers = emptyList(),
        )
    }
}
