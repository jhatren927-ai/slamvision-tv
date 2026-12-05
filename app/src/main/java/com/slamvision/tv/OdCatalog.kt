package com.slamvision.tv

import java.util.Locale

/** What a tape list shows. Every list is one query against the site's On Demand search. */
data class OdQuery(
    val kind: Kind,
    val channelId: String? = null,
    val wrestler: String? = null,
    val q: String? = null,
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
) {
    enum class Kind { CONTINUE, NEW, CHANNEL, WRESTLER, YEAR, SEARCH }

    val isLocal: Boolean get() = kind == Kind.CONTINUE

    val id: String get() = listOf(kind, channelId, wrestler, q?.lowercase(Locale.US), yearFrom, yearTo).joinToString("|")

    fun withYears(from: Int?, to: Int?) = copy(yearFrom = from, yearTo = to)
}

/** A tape list that loads 24 at a time as you scroll. */
class OdList(val query: OdQuery) {
    val items = ArrayList<Tape>()
    private val seen = HashSet<String>()
    var total = -1
    var nextPage = 1
    var hasMore = query.kind != OdQuery.Kind.CONTINUE
    var loading = false
    var failed = false
    var pagesScanned = 0
    /** True while a background refresh of page 1 is in flight (cached items may already be on screen). */
    var refreshing = false
    /** Cached or stale items are showing; a network refresh of page 1 should still run. */
    var needsRefresh = false
    var fetchedAt = 0L

    /** Multi-word searches the site can't match as a phrase: ask for one word, keep tapes matching all of them. */
    var serverQ: String? = query.q
    var mustMatch: List<String> = emptyList()

    /** Bumped whenever items change, so the screen knows to regroup. */
    var version = 0

    /** Channel lists keep every tape; mixed lists show a tape once even if several channels carry it. */
    private val dedupeByFile = query.kind != OdQuery.Kind.CHANNEL

    fun add(tapes: List<Tape>): Int {
        var n = 0
        for (t in tapes) {
            if (seen.add(if (dedupeByFile) t.fileKey else t.key)) { items.add(t); n++ }
        }
        version++
        return n
    }

    /** Drops already-shown tapes so a page-1 refresh can replace them with what the site has now. */
    fun resetItems() {
        items.clear()
        seen.clear()
        total = -1
        nextPage = 1
        hasMore = query.kind != OdQuery.Kind.CONTINUE
        pagesScanned = 0
        failed = false
        version++
    }
}

/** A row in the tape list on the right. */
sealed class OdItem {
    /** Header over a run of tapes from the same show or event. */
    data class Header(val text: String, val count: String) : OdItem()
    /** Thin line closing a group. */
    object Divider : OdItem()
    data class TapeRow(val tape: Tape, val primary: String, val secondary: String) : OdItem()
    data class ChannelLink(val channel: Channel) : OdItem()
    data class WrestlerLink(val wrestler: Wrestler) : OdItem()
    /** Year/decade filter at the top of a list. */
    object YearFilter : OdItem()
    val selectable: Boolean get() = this !is Header && this !is Divider
}

/** One entry in the middle column (a channel, a wrestler, a year). */
data class OdSub(val label: String, val badge: String, val count: Int, val query: OdQuery)

/** One entry in the left rail. */
class OdSection(val title: String, val kind: Kind, val subs: List<OdSub> = emptyList(), val emptyText: String = "") {
    enum class Kind { ARCHIVE, SEARCH, CONTINUE, LATER, NEW, GROUP }
}

/** Pure helpers for the On Demand screen (unit-tested). */
object OdCatalog {
    private val yearRe = Regex("""\b(19|20)\d{2}\b""")
    private val nonWord = Regex("""[^\p{L}\p{N}]+""")

    val DECADES: List<Pair<String, IntRange?>> = listOf("ALL YEARS" to null) +
        (1960..2020 step 10).map { "${it}s" to (it..it + 9) }

    fun decadeIndex(from: Int?, to: Int?): Int =
        DECADES.indexOfFirst { it.second?.first == from && it.second?.last == to }.coerceAtLeast(0)

    /** Normalised show name: "WCW Bash at the Beach 1994" and "… 1996" are the same show. */
    fun showKey(title: String): String =
        title.lowercase(Locale.US).replace(yearRe, " ").replace(nonWord, " ").trim()

    private fun showName(title: String): String =
        title.replace(yearRe, " ").replace(Regex("""\s+"""), " ").trim().trimEnd('-', '·', ':', ',', '(').trim()

    fun words(q: String): List<String> =
        q.lowercase(Locale.US).split(nonWord).filter { it.isNotBlank() }

    /** The word the site is most likely to match on its own (longest, ties go to the first). */
    fun bestWord(words: List<String>): String = words.maxByOrNull { it.length } ?: ""

    fun matchesAll(t: Tape, words: List<String>, channelName: String = ""): Boolean {
        if (words.isEmpty()) return true
        val hay = (listOf(t.title, t.episode, t.year, channelName) + t.wrestlers).joinToString(" ").lowercase(Locale.US)
        return words.all { hay.contains(it) }
    }

    fun channelMatches(c: Channel, words: List<String>): Boolean {
        if (words.isEmpty()) return false
        val hay = "${c.name} ${c.callsign} ${c.id} ${c.number}".lowercase(Locale.US)
        return words.all { hay.contains(it) }
    }

    private fun dateLabel(t: Tape): String = t.episode.ifBlank { t.year }.ifBlank { t.title }

    /**
     * Builds the visible rows. Runs of tapes from the same show get one header ("MEMPHIS WRESTLING · 24")
     * and each row then leads with what's different (usually the date), so you never scan the same title 24 times.
     */
    fun layout(items: List<Tape>, group: Boolean, meta: (Tape) -> List<String>, moreComing: Boolean): List<OdItem> {
        val out = ArrayList<OdItem>(items.size + 16)
        fun secondary(t: Tape, vararg first: String) =
            (first.toList() + meta(t)).filter { it.isNotBlank() }.distinct().joinToString("  ·  ")
        fun epYear(t: Tape) = listOf(t.episode, if (t.episode.contains(t.year)) "" else t.year)
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        if (!group) {
            items.forEach { out.add(OdItem.TapeRow(it, it.title, secondary(it, epYear(it)))) }
            return out
        }
        var i = 0
        var lastWasGroup = false
        while (i < items.size) {
            val key = showKey(items[i].title)
            var j = i + 1
            while (j < items.size && showKey(items[j].title) == key) j++
            val run = items.subList(i, j)
            if (run.size >= 2 && key.isNotEmpty()) {
                val sameTitle = run.all { it.title == run[0].title }
                val name = if (sameTitle) run[0].title else showName(run[0].title)
                val open = j == items.size && moreComing
                out.add(OdItem.Header(name.uppercase(Locale.US), "${run.size}${if (open) "+" else ""} TAPES"))
                run.forEach { t ->
                    if (sameTitle) out.add(OdItem.TapeRow(t, dateLabel(t), secondary(t, if (t.episode.contains(t.year)) "" else t.year)))
                    else out.add(OdItem.TapeRow(t, t.title, secondary(t, epYear(t))))
                }
                lastWasGroup = true
            } else {
                if (lastWasGroup) out.add(OdItem.Divider)
                run.forEach { t -> out.add(OdItem.TapeRow(t, t.title, secondary(t, epYear(t)))) }
                lastWasGroup = false
            }
            i = j
        }
        return out
    }

    private fun chSub(c: Channel) = OdSub(c.displayName(), c.number.toString().padStart(2, '0'), c.count, OdQuery(OdQuery.Kind.CHANNEL, channelId = c.id))

    /** Left rail: Search, Continue watching, Just added, channels by kind, wrestlers, years. */
    fun buildSections(channels: List<Channel>, wrestlers: List<Wrestler>?, hasContinue: Boolean, thisYear: Int, hasLater: Boolean = false): List<OdSection> {
        val out = ArrayList<OdSection>()
        // First tile: Search Archive.org & Watch (its own screen, watch only).
        out.add(OdSection("SEARCH ARCHIVE.ORG", OdSection.Kind.ARCHIVE))
        out.add(OdSection("SEARCH", OdSection.Kind.SEARCH))
        if (hasContinue) out.add(OdSection("CONTINUE WATCHING", OdSection.Kind.CONTINUE))
        // Archive.org search results saved on this TV (opens the search screen's grid)
        if (hasLater) out.add(OdSection("WATCH LATER", OdSection.Kind.LATER))
        out.add(OdSection("JUST ADDED", OdSection.Kind.NEW))
        val sorted = channels.sortedBy { it.number }
        val byCat = sorted.groupBy { it.category.lowercase(Locale.US) }
        val promotions = byCat["promotions"].orEmpty()
        val showsEras = sorted.filter { it.category.lowercase(Locale.US) in setOf("shows", "eras") }
        val networks = byCat["wrestlers"].orEmpty()
        val rest = sorted - (promotions + showsEras + networks).toSet()
        if (promotions.isNotEmpty()) out.add(OdSection("PROMOTIONS", OdSection.Kind.GROUP, promotions.map(::chSub)))
        if (showsEras.isNotEmpty()) out.add(OdSection("SHOWS & ERAS", OdSection.Kind.GROUP, showsEras.map(::chSub)))
        if (networks.isNotEmpty()) out.add(OdSection("STAR CHANNELS", OdSection.Kind.GROUP, networks.map(::chSub)))
        if (rest.isNotEmpty()) out.add(OdSection("MORE CHANNELS", OdSection.Kind.GROUP, rest.map(::chSub)))
        out.add(OdSection("WRESTLERS", OdSection.Kind.GROUP,
            wrestlers.orEmpty().map { OdSub(it.name, "", it.tapes, OdQuery(OdQuery.Kind.WRESTLER, wrestler = it.name)) },
            if (wrestlers == null) "LOADING WRESTLERS…" else "NO WRESTLERS TAGGED YET"))
        out.add(OdSection("BY YEAR", OdSection.Kind.GROUP,
            (thisYear downTo 1960).map { OdSub(it.toString(), "", 0, OdQuery(OdQuery.Kind.YEAR, yearFrom = it, yearTo = it)) }))
        return out
    }
}

/** Loads tape lists from the site. [fetch] runs on a background thread, [apply] on the main thread. */
object OdLoader {
    /** Re-check the site when a list is older than this, even if we still have it in memory. */
    const val STALE_MS = 10 * 60_000L
    /** Page 2+ can be served from cache without a network trip if it is newer than this. */
    const val FRESH_MS = 10 * 60_000L

    class Fetched(val page: TapePage, val pageNo: Int, val serverQ: String?, val mustMatch: List<String>)

    fun urlFor(list: OdList, pageNo: Int): String {
        val q = list.query
        return when (q.kind) {
            OdQuery.Kind.NEW -> Api.onDemandNewUrl(40)
            OdQuery.Kind.CONTINUE -> ""
            else -> Api.onDemandUrl(Api.BASE, list.serverQ, q.channelId, q.wrestler, q.yearFrom, q.yearTo, pageNo)
        }
    }

    fun parseResponse(list: OdList, text: String, pageNo: Int, serverQ: String? = list.serverQ, mustMatch: List<String> = list.mustMatch): Fetched =
        when (list.query.kind) {
            OdQuery.Kind.NEW -> Fetched(TapePage(Api.parseTapes(text), -1, 1, false), pageNo, null, emptyList())
            else -> Fetched(Api.parseTapePage(text), pageNo, serverQ, mustMatch)
        }

    fun readCached(list: OdList, pageNo: Int): Fetched? {
        if (list.query.isLocal) return null
        val url = urlFor(list, pageNo)
        if (url.isEmpty()) return null
        val e = OdCache.get(url) ?: return null
        return runCatching { parseResponse(list, e.text, pageNo) }.getOrNull()
    }

    /** Puts cached tapes on the list without ending a load that's still going to the network. */
    fun applyCached(list: OdList, f: Fetched) {
        keepAndAdd(list, f, replacePage1 = list.items.isNotEmpty() && f.pageNo == 1)
        list.needsRefresh = true
    }

    fun fetch(list: OdList, forceNetwork: Boolean = true): Fetched {
        val q = list.query
        val pageNo = if (list.refreshing || list.needsRefresh) 1 else list.nextPage
        return when (q.kind) {
            OdQuery.Kind.NEW -> Fetched(loadNew(forceNetwork), pageNo, null, emptyList())
            OdQuery.Kind.CONTINUE ->
                Fetched(TapePage(emptyList(), list.items.size, 1, false), pageNo, null, emptyList())
            else -> {
                var serverQ = list.serverQ
                var must = list.mustMatch
                var p = loadPage(q, serverQ, pageNo, forceNetwork)
                val words = OdCatalog.words(q.q ?: "")
                if (q.kind == OdQuery.Kind.SEARCH && pageNo == 1 && p.total == 0 && words.size > 1 && must.isEmpty()) {
                    // The site matches whole phrases, so "sting hogan" finds nothing. Ask for one word, keep tapes with all of them.
                    serverQ = OdCatalog.bestWord(words)
                    must = words
                    p = loadPage(q, serverQ, pageNo, forceNetwork)
                }
                Fetched(p, pageNo, serverQ, must)
            }
        }
    }

    private fun loadNew(forceNetwork: Boolean): TapePage {
        val url = Api.onDemandNewUrl(40)
        if (!forceNetwork) {
            cachedText(url)?.let { return TapePage(Api.parseTapes(it), -1, 1, false) }
        }
        val text = Api.getText(url)
        OdCache.put(url, text)
        return TapePage(Api.parseTapes(text), -1, 1, false)
    }

    private fun loadPage(q: OdQuery, serverQ: String?, pageNo: Int, forceNetwork: Boolean): TapePage {
        val url = Api.onDemandUrl(Api.BASE, serverQ, q.channelId, q.wrestler, q.yearFrom, q.yearTo, pageNo)
        if (!forceNetwork) {
            cachedText(url)?.let { return Api.parseTapePage(it) }
        }
        val text = Api.getText(url)
        OdCache.put(url, text)
        return Api.parseTapePage(text)
    }

    private fun cachedText(url: String): String? {
        val e = OdCache.get(url) ?: return null
        if (System.currentTimeMillis() - e.savedAt >= FRESH_MS) return null
        return e.text
    }

    fun apply(list: OdList, result: Result<Fetched>, channels: List<Channel>) {
        list.loading = false
        list.refreshing = false
        result.onSuccess { f ->
            list.serverQ = f.serverQ ?: list.serverQ
            list.mustMatch = f.mustMatch
            keepAndAdd(list, f, replacePage1 = f.pageNo == 1 && list.items.isNotEmpty(), channels)
            list.nextPage = f.pageNo + 1
            list.needsRefresh = false
            list.fetchedAt = System.currentTimeMillis()
        }.onFailure {
            if (list.items.isEmpty()) list.failed = true
            else list.fetchedAt = System.currentTimeMillis()
        }
    }

    private fun keepAndAdd(list: OdList, f: Fetched, replacePage1: Boolean, channels: List<Channel> = emptyList()) {
        val keep = if (f.mustMatch.isEmpty()) f.page.items
        else f.page.items.filter { t -> OdCatalog.matchesAll(t, f.mustMatch, channels.firstOrNull { it.id == t.channelId }?.name ?: "") }
        if (replacePage1) list.resetItems()
        list.add(keep)
        list.pagesScanned++
        if (f.page.total >= 0 && f.mustMatch.isEmpty()) list.total = f.page.total
        list.hasMore = f.page.hasMore && f.page.items.isNotEmpty()
    }
}
