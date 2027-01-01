package com.slamvision.tv

import java.util.Locale

data class Channel(
    val id: String,
    val number: Int,
    val callsign: String,
    val name: String,
    val tagline: String,
    /** Site category: promotions, shows, eras or wrestlers. */
    val category: String = "",
    /** How many tapes the site says this channel has. */
    val count: Int = 0,
) {
    /** Viewer-facing name. The site still sends "Random wrestling" for Surprise TV. */
    fun displayName(): String = ChannelNames.display(id, name, callsign)
}

object ChannelNames {
    fun display(id: String, name: String, callsign: String = ""): String {
        val n = name.trim()
        if (id.equals("rndm", ignoreCase = true) ||
            n.equals("Random wrestling", ignoreCase = true) ||
            n.equals("Random", ignoreCase = true)
        ) return "Surprise TV"
        if (n.equals("wwe", ignoreCase = true) || n.equals("wwf", ignoreCase = true) || n.equals("wwwf", ignoreCase = true)) {
            return n.uppercase(Locale.US)
        }
        return n
    }
}

/** One row from GET /api/ratings/top-channels (Nielsen box). */
data class RatingRow(
    val rank: Int,
    val channelId: String,
    val number: Int,
    val callsign: String,
    val name: String,
    val views7: Int,
    val share: Int,
) {
    fun displayName(): String = ChannelNames.display(channelId, name, callsign)
}

data class Program(
    val id: String,
    val title: String,
    val episode: String?,
    val durationSec: Double,
    val streamUrl: String?,
    val year: String?,
)

data class Slot(
    val program: Program,
    val startMs: Long,
    val endMs: Long,
    val block: String?,
) {
    fun contains(t: Long) = t in startMs until endMs
}

/** The same tape from one Archive.org server (or Archive's own smaller file of it): GET /api/archive/faster. */
data class FastSource(val url: String, val host: String, val mbps: Double?, val lighter: Boolean, val label: String?)

data class NowPlaying(
    val channel: Channel?,
    val serverTimeMs: Long,
    val current: Slot?,
    val offsetSec: Double,
    val upNext: List<Slot>,
    /** The site's "find another copy" search for what's on (BACK menu › FIND ANOTHER COPY). */
    val findQuery: String? = null,
)

data class GuideRow(val channel: Channel, val slots: List<Slot>)

data class Guide(
    val serverTimeMs: Long,
    val windowStartMs: Long,
    val windowEndMs: Long,
    val rows: List<GuideRow>,
)

data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val message: String,
    val downloaderCode: String,
    val url: String,
)

/** One On Demand tape. Some tapes are split across several files (parts) that play back to back. */
data class TapePart(val url: String, val durationSec: Double, val title: String)

data class Tape(
    val key: String,
    val channelId: String,
    val identifier: String,
    val title: String,
    val episode: String,
    val year: String,
    val durationSec: Double,
    val parts: List<TapePart>,
    val wrestlers: List<String>,
) {
    val playable: Boolean get() = parts.isNotEmpty()

    /** Same video file = same tape, even when two channels carry it. */
    val fileKey: String get() = parts.firstOrNull()?.url ?: key

    /** Seconds into the whole tape at [partIndex] + [posSec]. */
    fun elapsedSec(partIndex: Int, posSec: Double): Double =
        parts.take(partIndex.coerceIn(0, parts.size)).sumOf { it.durationSec } + posSec

    /** Inverse of [elapsedSec]: which part and offset a whole-tape position falls in. */
    fun locate(elapsed: Double): Pair<Int, Double> {
        var rest = elapsed.coerceAtLeast(0.0)
        for ((i, p) in parts.withIndex()) {
            if (rest < p.durationSec || i == parts.lastIndex) return i to rest
            rest -= p.durationSec
        }
        return 0 to 0.0
    }
}

data class TapePage(val items: List<Tape>, val total: Int, val page: Int, val hasMore: Boolean)

/** A wrestler the site has tagged on tapes, with how many tapes. */
data class Wrestler(val name: String, val tapes: Int)
