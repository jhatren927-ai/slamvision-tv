package com.slamvision.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.zip.GZIPInputStream

object Api {
    val BASE: String = BuildConfig.API_BASE.trimEnd('/')
    // The site's API rejects requests without a browser-style User-Agent.
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android) SlamVisionTV/" + BuildConfig.VERSION_NAME

    fun getText(url: String): String = request("GET", url)

    fun request(method: String, url: String, jsonBody: String? = null): String {
        var lastError: IOException? = null
        repeat(2) { attempt ->
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 10_000
                c.readTimeout = 15_000
                c.instanceFollowRedirects = true
                c.requestMethod = method
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Accept", "application/json")
                // Ask for gzip ourselves so we can unwrap it on both Android and the JVM unit tests.
                c.setRequestProperty("Accept-Encoding", "gzip")
                if (jsonBody != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                }
                val code = c.responseCode
                if (code == 204) return ""
                val stream = if (code in 200..299) c.inputStream else (c.errorStream ?: c.inputStream)
                val text = if (stream != null) readBody(c.contentEncoding, stream) else ""
                if (code !in 200..299) throw IOException("HTTP $code for $url${if (text.isNotBlank()) ": $text" else ""}")
                return text
            } catch (e: IOException) {
                lastError = e
                if (attempt == 0) Thread.sleep(800)
            } finally {
                c.disconnect()
            }
        }
        throw lastError ?: IOException("request failed: $url")
    }

    /** Unwraps a gzip body when the server (or a test) says the payload is compressed. */
    fun readBody(contentEncoding: String?, stream: InputStream): String {
        val enc = contentEncoding?.lowercase(Locale.US) ?: ""
        val input = if ("gzip" in enc) GZIPInputStream(stream) else stream
        return input.bufferedReader().use { it.readText() }
    }

    /** Fetches and runs [parse], syncing the clock against the server_time in the response when present. */
    private fun <T> fetch(url: String, parse: (String) -> T, serverTime: (T) -> Long?): T {
        val before = System.currentTimeMillis()
        val text = getText(url)
        val after = System.currentTimeMillis()
        val result = parse(text)
        serverTime(result)?.takeIf { it > 0 }?.let { ServerClock.update(it, before, after) }
        return result
    }

    fun channels(): List<Channel> = parseChannels(getText("$BASE/api/channels"))

    /**
     * The site's own guide asks for 3 hours starting at the top of the current hour, which runs out
     * after ~1 hour in a 2-hour TV grid. Ask for 6 (the site allows up to 12) so the grid never shows
     * empty space, even when the guide is scrolled right or left open.
     */
    const val GUIDE_HOURS = 6

    fun guideUrl(base: String = BASE): String = "$base/api/guide?hours=$GUIDE_HOURS"

    fun guide(): Guide = fetch(guideUrl(), ::parseGuide) { it.serverTimeMs }

    fun now(channelId: String): NowPlaying =
        fetch("$BASE/api/channels/${URLEncoder.encode(channelId, "UTF-8")}/now", ::parseNow) { it.serverTimeMs }

    fun update(url: String): UpdateInfo = parseUpdate(getText(url))

    /** Lighter copy switch: the tape on screen from the fastest Archive.org servers, tested at [atSec] into the file. */
    fun fasterUrl(base: String, url: String, atSec: Long): String =
        "$base/api/archive/faster?url=${URLEncoder.encode(url, "UTF-8")}&at=${atSec.coerceAtLeast(0)}"

    fun faster(url: String, atSec: Long): List<FastSource> = parseFaster(getText(fasterUrl(BASE, url, atSec)))

    fun parseFaster(text: String): List<FastSource> {
        val arr = JSONObject(text).optJSONArray("sources") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val u = o.str("url") ?: return@mapNotNull null
            FastSource(u, o.str("host") ?: "", if (o.isNull("mbps") || !o.has("mbps")) null else o.optDouble("mbps"),
                o.optBoolean("lighter", false), o.str("label"))
        }
    }

    /** One page (24 tapes) of a channel's On Demand shelf. The site requires a filter, so we browse by channel. */
    fun onDemandPage(channelId: String, page: Int): TapePage =
        parseTapePage(getText("$BASE/api/ondemand?page=$page&channel_id=${URLEncoder.encode(channelId, "UTF-8")}"))

    /**
     * One page (24 tapes) of the site's On Demand search. The site searches all ~35k tapes itself
     * (title, show, date, wrestlers), so the TV never has to download the whole catalogue.
     */
    fun onDemandQuery(q: String?, channelId: String?, wrestler: String?, yearFrom: Int?, yearTo: Int?, page: Int): TapePage =
        parseTapePage(getText(onDemandUrl(BASE, q, channelId, wrestler, yearFrom, yearTo, page)))

    fun onDemandUrl(base: String, q: String?, channelId: String?, wrestler: String?, yearFrom: Int?, yearTo: Int?, page: Int): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val sb = StringBuilder("$base/api/ondemand?page=$page")
        if (!q.isNullOrBlank()) sb.append("&q=").append(e(q.trim()))
        if (!channelId.isNullOrBlank()) sb.append("&channel_id=").append(e(channelId))
        if (!wrestler.isNullOrBlank()) sb.append("&wrestler=").append(e(wrestler))
        if (yearFrom != null) sb.append("&year_from=").append(yearFrom)
        if (yearTo != null) sb.append("&year_to=").append(yearTo)
        return sb.toString()
    }

    fun onDemandWrestlersUrl(): String = "$BASE/api/ondemand/wrestlers"

    fun onDemandWrestlers(): List<Wrestler> = parseWrestlers(getText(onDemandWrestlersUrl()))


    fun parseWrestlers(text: String): List<Wrestler> {
        val arr = JSONArray(text)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val n = o.str("name") ?: return@mapNotNull null
            Wrestler(n, o.optInt("tapes", 0))
        }
    }

    fun onDemandNewUrl(limit: Int = 40): String = "$BASE/api/ondemand/new?limit=$limit"

    fun onDemandNew(limit: Int = 40): List<Tape> = parseTapes(getText(onDemandNewUrl(limit)))

    fun ratingsTopUrl(): String = "$BASE/api/ratings/top-channels"
    fun ratingsTop(): List<RatingRow> = parseRatings(getText(ratingsTopUrl()))

    fun parseRatings(text: String): List<RatingRow> {
        val arr = JSONArray(text)
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.str("channel_id") ?: return@mapNotNull null
            RatingRow(
                rank = o.optInt("rank", i + 1),
                channelId = id,
                number = o.optInt("number", 0),
                callsign = o.str("callsign") ?: id.uppercase(Locale.US),
                name = o.str("name") ?: id,
                views7 = o.optInt("views_7", 0),
                share = o.optInt("share", 0),
            )
        }.sortedBy { it.rank }
    }

    /** Same body the website POSTs to /api/submissions/report. [website] is a honeypot and must stay empty. */
    fun reportWrongChannelPayload(channelId: String, identifier: String, channelName: String, title: String): String =
        JSONObject()
            .put("problem", "wrong_channel")
            .put("tape", "$channelId|$identifier")
            .put("channel_id", channelId)
            .put("note", "Tapped \"Wrong channel\" on the TV: \"$title\" was airing on $channelName")
            .put("website", "")
            .toString()

    fun reportWrongChannel(channelId: String, identifier: String, channelName: String, title: String): String {
        val text = request("POST", "$BASE/api/submissions/report", reportWrongChannelPayload(channelId, identifier, channelName, title))
        if (text.isBlank()) return "Thanks, reported"
        return runCatching { JSONObject(text).str("message") }.getOrNull() ?: "Thanks, reported"
    }

    /**
     * Anonymous view ping used by the site so TV viewers count toward Nielsen ratings.
     * [kind] is "live" or "vod". A 204 is success.
     */
    fun ratingsPing(channelId: String, kind: String, view: Boolean, minutes: Int, programId: String?) {
        val body = JSONObject()
            .put("channel_id", channelId)
            .put("kind", kind)
            .put("view", view)
            .put("minutes", minutes)
        if (programId.isNullOrBlank()) body.put("program_id", JSONObject.NULL) else body.put("program_id", programId)
        request("POST", "$BASE/api/ratings/ping", body.toString())
    }

    // ---------- parsing (pure, unit-tested) ----------

    private fun JSONObject.str(name: String): String? =
        if (has(name) && !isNull(name)) optString(name).takeIf { it.isNotBlank() } else null

    fun parseChannel(o: JSONObject) = Channel(
        id = o.getString("id"),
        number = o.optInt("number", 0),
        callsign = o.str("callsign") ?: o.getString("id").uppercase(),
        name = o.str("name") ?: o.getString("id"),
        tagline = o.str("tagline") ?: "",
        category = o.str("category") ?: "",
        count = o.optInt("program_count", 0),
    )

    fun parseChannels(text: String): List<Channel> {
        val arr = JSONArray(text)
        return (0 until arr.length()).mapNotNull { i ->
            runCatching { parseChannel(arr.getJSONObject(i)) }.getOrNull()
        }.sortedBy { it.number }
    }

    fun parseProgram(o: JSONObject) = Program(
        id = o.str("id") ?: o.str("identifier") ?: "",
        title = o.str("title") ?: o.str("raw_title") ?: "Untitled",
        episode = o.str("episode"),
        durationSec = o.optDouble("duration", 0.0).let { if (it.isNaN()) 0.0 else it },
        streamUrl = o.str("stream_url"),
        year = o.str("year"),
    )

    fun parseSlot(o: JSONObject): Slot? {
        val p = o.optJSONObject("program") ?: return null
        val start = TimeUtil.parseIso(o.str("start")) ?: return null
        val end = TimeUtil.parseIso(o.str("end")) ?: return null
        return Slot(parseProgram(p), start, end, o.str("block"))
    }

    fun parseGuide(text: String): Guide {
        val o = JSONObject(text)
        val rowsJson = o.optJSONArray("rows") ?: JSONArray()
        val rows = (0 until rowsJson.length()).mapNotNull { i ->
            val r = rowsJson.optJSONObject(i) ?: return@mapNotNull null
            val ch = r.optJSONObject("channel")?.let { runCatching { parseChannel(it) }.getOrNull() } ?: return@mapNotNull null
            val slotsJson = r.optJSONArray("slots") ?: JSONArray()
            val slots = (0 until slotsJson.length()).mapNotNull { j -> slotsJson.optJSONObject(j)?.let(::parseSlot) }
                .sortedBy { it.startMs }
            GuideRow(ch, slots)
        }.sortedBy { it.channel.number }
        return Guide(
            serverTimeMs = TimeUtil.parseIso(o.str("server_time")) ?: 0L,
            windowStartMs = TimeUtil.parseIso(o.str("window_start")) ?: 0L,
            windowEndMs = TimeUtil.parseIso(o.str("window_end")) ?: 0L,
            rows = rows,
        )
    }

    /**
     * The guide feed only carries id/number/callsign/name for each channel. Swap in the full channel
     * from /api/channels (tagline, category) so empty rows and the banner have real text, not "TBA".
     */
    fun withChannelInfo(g: Guide, channels: List<Channel>): Guide {
        if (channels.isEmpty()) return g
        val byId = channels.associateBy { it.id }
        return g.copy(rows = g.rows.map { r -> byId[r.channel.id]?.let { r.copy(channel = it) } ?: r })
    }

    fun parseNow(text: String): NowPlaying {
        val o = JSONObject(text)
        val upJson = o.optJSONArray("up_next") ?: JSONArray()
        return NowPlaying(
            channel = o.optJSONObject("channel")?.let { runCatching { parseChannel(it) }.getOrNull() },
            serverTimeMs = TimeUtil.parseIso(o.str("server_time")) ?: 0L,
            current = o.optJSONObject("current")?.let(::parseSlot),
            offsetSec = o.optDouble("offset_seconds", 0.0).let { if (it.isNaN()) 0.0 else it },
            upNext = (0 until upJson.length()).mapNotNull { upJson.optJSONObject(it)?.let(::parseSlot) },
            findQuery = o.str("find_query")?.ifBlank { null },
        )
    }

    fun parseUpdate(text: String): UpdateInfo {
        val o = JSONObject(text)
        return UpdateInfo(
            versionCode = o.getInt("versionCode"),
            versionName = o.str("versionName") ?: "",
            message = o.str("message") ?: "",
            downloaderCode = o.str("downloaderCode") ?: "",
            url = o.str("url") ?: "",
        )
    }

    fun parseTape(o: JSONObject): Tape? {
        val partsJson = o.optJSONArray("parts") ?: JSONArray()
        val parts = (0 until partsJson.length()).mapNotNull { i ->
            val p = partsJson.optJSONObject(i) ?: return@mapNotNull null
            val url = p.str("stream_url") ?: return@mapNotNull null
            TapePart(url, p.optDouble("duration", 0.0).let { if (it.isNaN() || it < 0) 0.0 else it }, p.str("title") ?: "")
        }
        val key = o.str("key") ?: o.str("identifier") ?: return null
        val wJson = o.optJSONArray("wrestlers") ?: JSONArray()
        val dur = o.optDouble("duration", 0.0).let { if (it.isNaN() || it <= 0) parts.sumOf { p -> p.durationSec } else it }
        return Tape(
            key = key,
            channelId = o.str("channel_id") ?: "",
            identifier = o.str("identifier") ?: "",
            title = o.str("title") ?: "Untitled tape",
            episode = o.str("episode") ?: "",
            year = o.str("year") ?: "",
            durationSec = dur,
            parts = parts,
            wrestlers = (0 until wJson.length()).mapNotNull { wJson.optString(it).takeIf { s -> s.isNotBlank() } },
        )
    }

    fun parseTapes(text: String): List<Tape> {
        val arr = JSONArray(text)
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { runCatching { parseTape(it) }.getOrNull() } }
    }

    fun parseTapePage(text: String): TapePage {
        val o = JSONObject(text)
        val arr = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { runCatching { parseTape(it) }.getOrNull() } }
        return TapePage(items, o.optInt("total", items.size), o.optInt("page", 1), o.optBoolean("has_more", false))
    }

    /** Serialises a tape for the local "Continue watching" shelf (same shape the site sends). */
    fun tapeToJson(t: Tape): JSONObject = JSONObject()
        .put("key", t.key).put("channel_id", t.channelId).put("identifier", t.identifier)
        .put("title", t.title).put("episode", t.episode).put("year", t.year).put("duration", t.durationSec)
        .put("wrestlers", JSONArray(t.wrestlers))
        .put("parts", JSONArray().also { a -> t.parts.forEach { p ->
            a.put(JSONObject().put("stream_url", p.url).put("duration", p.durationSec).put("title", p.title)) } })
}
