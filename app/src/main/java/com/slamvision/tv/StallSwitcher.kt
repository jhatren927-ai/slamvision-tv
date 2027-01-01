package com.slamvision.tv

/**
 * Lighter copy switch: when an Archive.org tape keeps stalling, the player asks SlamVision for the SAME file on the
 * fastest Archive.org server (or Archive's own smaller file of the same upload) and carries on at the same spot.
 * Never another person's upload. Pure logic (no Android), so it is unit-tested on its own.
 */
class StallSwitcher(private val clock: () -> Long = System::currentTimeMillis) {
    /** The tape's own archive.org/download link (null = not an Archive tape: nothing to switch). */
    var base: String? = null
        private set
    var switches = 0
        private set
    var busy = false
    /** The picture has come in since the last (re)start: later waits are real stalls. */
    var played = false
    private var graceUntil = 0L
    private val tried = HashSet<String>()
    private val stalls = ArrayDeque<Long>()

    fun reset(url: String?) {
        base = url?.takeIf { isArchiveLink(it) }
        tried.clear()
        if (url != null) tried.add(url)
        stalls.clear()
        switches = 0
        busy = false
        played = false
        graceUntil = 0
    }

    /** A seek makes the player wait for a moment: that is not a stall. */
    fun seeking() {
        graceUntil = clock() + GRACE_MS
    }

    /** The player started waiting mid-show. True when it is time to look for a faster server (3 stalls in 2 min). */
    fun onStall(): Boolean {
        if (base == null || !played || clock() < graceUntil) return false
        val now = clock()
        while (stalls.isNotEmpty() && now - stalls.first() > WINDOW_MS) stalls.removeFirst()
        stalls.addLast(now)
        return stalls.size >= STALLS
    }

    /** Counts as a real mid-show stall (for the one-long-stall timer). */
    fun stallCounts(): Boolean = base != null && played && clock() >= graceUntil

    fun canSwitch(): Boolean = base != null && !busy && switches < MAX_SWITCHES

    /** The first source not tried yet for this tape, marked as tried. */
    fun pick(sources: List<FastSource>): FastSource? {
        val s = sources.firstOrNull { it.url !in tried } ?: return null
        tried.add(s.url)
        switches++
        stalls.clear()
        played = false
        graceUntil = clock() + 2 * GRACE_MS
        return s
    }

    companion object {
        const val STALLS = 3
        const val WINDOW_MS = 120_000L
        const val LONG_STALL_MS = 8_000L
        const val SLOW_START_MS = 15_000L
        const val MAX_SWITCHES = 3
        const val GRACE_MS = 2_000L
        private val ARCHIVE = Regex("^https?://(www\\.)?archive\\.org/download/", RegexOption.IGNORE_CASE)
        fun isArchiveLink(url: String): Boolean = ARCHIVE.containsMatchIn(url)
    }
}
