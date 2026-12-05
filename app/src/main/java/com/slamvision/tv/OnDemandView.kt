package com.slamvision.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextPaint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * On Demand library, built for a TV remote:
 *   left rail  — Search, Continue watching, For you, Just added, Promotions, Shows & eras, Star channels, Wrestlers, By year
 *   middle     — the channels / wrestlers / years in that section (or the on-screen keyboard for Search)
 *   right      — a clean text list of tapes, grouped by show, loading 24 at a time from the site
 * No thumbnails: archive.org only has one picture per upload, and one upload can hold hundreds of tapes,
 * so pictures repeated. Each row leads with what makes that tape different instead.
 */
class OnDemandView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    interface Listener {
        fun onPlayTape(tape: Tape, resume: Boolean)
        fun onCloseOnDemand()
        fun onLoadList(list: OdList)
        fun onVoiceSearch()
        fun onOpenArchiveSearch()
        fun onOpenArchiveLater()
    }

    private enum class Focus { RAIL, SUB, LIST }

    var listener: Listener? = null
    var bookmarks: Bookmarks? = null
    /** Archive.org results saved on this TV: the WATCH LATER rail entry shows when it has any. */
    var archiveLater: ArchiveWatchLater? = null
    var voiceAvailable = false
    private var channels: List<Channel> = emptyList()
    private var channelById: Map<String, Channel> = emptyMap()
    private var wrestlers: List<Wrestler>? = null
    private var continueList = OdList(OdQuery(OdQuery.Kind.CONTINUE))

    private var sections: List<OdSection> = emptyList()
    private var sec = 0
    private var focus = Focus.RAIL
    private val subSel = HashMap<String, Int>()
    private val subTop = HashMap<String, Int>()
    private val decade = HashMap<String, Int>()           // base list id -> DECADES index
    private val listSel = HashMap<String, String>()        // list id -> selected row key
    private val listTopKey = HashMap<String, Int>()
    private val lists = object : LinkedHashMap<String, OdList>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OdList>?) = size > 40
    }
    private var query = ""
    private var kbRow = 0
    private var kbCol = 0
    private var message: String? = "LOADING THE TAPE LIBRARY…"
    private var openedOnce = false

    // rows of the list currently shown
    private var rows: List<OdItem> = emptyList()
    private var rowsFor = ""
    private var rowsVersion = -1
    private var sel = 0
    private var top = 0
    /** Cursor was placed for you (not moved yet), so it can hop onto the first tape once tapes arrive. */
    private var autoSel = true

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    private val navy = Color.rgb(0, 17, 68)
    private val deep = Color.rgb(0, 10, 40)
    private val panel = Color.rgb(6, 22, 70)
    private val blue = Color.rgb(0, 34, 136)
    private val yellow = Color.rgb(250, 204, 21)
    private val dim = Color.rgb(159, 179, 217)
    private val faint = Color.rgb(90, 110, 160)
    private val cyan = Color.rgb(143, 211, 255)
    private val red = Color.rgb(239, 68, 68)
    private val paper = Color.rgb(236, 232, 222)
    private val lift = Color.rgb(16, 32, 86)
    private val liftQuiet = Color.rgb(8, 20, 62)

    private var u = 1f
    private var bodyTop = 0f
    private var bodyBottom = 0f
    private var subRowH = 0f
    private var subVisible = 1
    private var listVisibleTapes = 6

    // hit areas for touch, refreshed every frame
    private var railX = 0f
    private var subX = 0f
    private var listX = 0f
    private val railHits = ArrayList<Pair<Float, Int>>()
    private val subHits = ArrayList<Pair<Float, Int>>()
    private val listHits = ArrayList<Pair<Float, Int>>()
    private val kbHits = ArrayList<Triple<RectF, Int, Int>>()

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var searchTyping = false
    private val searchRunnable = Runnable { searchTyping = false; invalidate() }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    companion object {
        fun hms(sec: Double): String {
            val s = sec.toLong().coerceAtLeast(0)
            return if (s >= 3600) "%d:%02d:%02d".format(Locale.US, s / 3600, (s / 60) % 60, s % 60)
            else "%d:%02d".format(Locale.US, s / 60, s % 60)
        }

        private const val SPACE = "SPACE"
        private const val DEL = "DEL"
        private const val CLEAR = "CLEAR"
        private const val VOICE = "VOICE SEARCH"
    }

    private class Key(val label: String, val span: Int)

    private val keyboard: List<List<Key>> by lazy {
        val chars = ('A'..'Z').map { it.toString() } + (1..9).map { it.toString() } + "0"
        val grid = chars.chunked(6).map { row -> row.map { Key(it, 1) } }
        grid + listOf(listOf(Key(SPACE, 2), Key(DEL, 2), Key(CLEAR, 2)))
    }

    private fun kbRows(): List<List<Key>> = if (voiceAvailable) keyboard + listOf(listOf(Key(VOICE, 6))) else keyboard

    // ------------------------------------------------------------------ data in

    fun setChannels(list: List<Channel>) {
        channels = list
        channelById = list.associateBy { it.id }
        rebuildSections()
    }

    fun setWrestlers(list: List<Wrestler>) {
        wrestlers = list
        rebuildSections()
    }

    fun hasWrestlers() = wrestlers != null

    /** Test hook: jump to a rail section and optional middle-column row. */
    fun debugSelect(sectionTitle: String, subLabel: String? = null, focusList: Boolean = true) {
        val i = sections.indexOfFirst { it.title.equals(sectionTitle, ignoreCase = true) }
        if (i < 0) return
        sec = i
        val s = sections[i]
        if (subLabel != null && s.subs.isNotEmpty()) {
            val si = s.subs.indexOfFirst { it.label.contains(subLabel, ignoreCase = true) }.takeIf { it >= 0 } ?: 0
            subSel[s.title] = si
        }
        focus = if (focusList && (s.kind != OdSection.Kind.SEARCH)) Focus.LIST else Focus.RAIL
        rowsVersion = -1
        invalidate()
    }

    /** Called every time On Demand opens: refreshes Continue watching, keeps your place everywhere else. */
    fun open(continueWatching: List<Tape>) {
        continueList = OdList(OdQuery(OdQuery.Kind.CONTINUE)).also { it.add(continueWatching); it.total = it.items.size; it.hasMore = false }
        val now = System.currentTimeMillis()
        lists.values.forEach {
            if (it.failed) it.failed = false
            if (it.query.kind != OdQuery.Kind.CONTINUE && it.fetchedAt > 0 && now - it.fetchedAt > OdLoader.STALE_MS) {
                it.needsRefresh = true
            }
        }
        val first = !openedOnce
        openedOnce = true
        rebuildSections()
        if (first || focus == Focus.RAIL) {
            val start = if (first) sections.indexOfFirst { it.kind == OdSection.Kind.CONTINUE }.takeIf { it >= 0 }
                ?: sections.indexOfFirst { it.kind == OdSection.Kind.NEW } else sec
            sec = start.coerceIn(0, max(0, sections.lastIndex))
        }
        rowsVersion = -1
        invalidate()
    }

    private fun rebuildSections() {
        val oldTitle = sections.getOrNull(sec)?.title
        sections = OdCatalog.buildSections(channels, wrestlers, continueList.items.isNotEmpty(), Calendar.getInstance().get(Calendar.YEAR),
            hasLater = (archiveLater?.count() ?: 0) > 0)
        sec = sections.indexOfFirst { it.title == oldTitle }.takeIf { it >= 0 } ?: sec.coerceIn(0, max(0, sections.lastIndex))
        if (sections.getOrNull(sec)?.kind == OdSection.Kind.CONTINUE && continueList.items.isEmpty()) sec = 0
        message = if (channels.isEmpty()) message else null
        rowsVersion = -1
        invalidate()
    }

    fun showMessage(m: String) { message = m; invalidate() }

    /** The activity finished loading a page (or failed). */
    fun listUpdated() = invalidate()

    fun setQuery(q: String) {
        query = q.take(60)
        sections.indexOfFirst { it.kind == OdSection.Kind.SEARCH }.takeIf { it >= 0 }?.let { sec = it }
        focus = Focus.LIST
        rowsVersion = -1
        invalidate()
    }

    // ------------------------------------------------------------------ current list

    private fun section(): OdSection? = sections.getOrNull(sec)

    private fun subIndex(s: OdSection): Int = (subSel[s.title] ?: 0).coerceIn(0, max(0, s.subs.lastIndex))

    private fun baseQuery(): OdQuery? {
        val s = section() ?: return null
        return when (s.kind) {
            OdSection.Kind.ARCHIVE, OdSection.Kind.LATER -> null
            OdSection.Kind.SEARCH -> query.trim().takeIf { it.length >= 2 }?.let { OdQuery(OdQuery.Kind.SEARCH, q = it) }
            OdSection.Kind.CONTINUE -> continueList.query
            OdSection.Kind.NEW -> OdQuery(OdQuery.Kind.NEW)
            OdSection.Kind.GROUP -> s.subs.getOrNull(subIndex(s))?.query
        }
    }

    private fun filterable(q: OdQuery?) = q != null && q.kind in setOf(OdQuery.Kind.CHANNEL, OdQuery.Kind.WRESTLER, OdQuery.Kind.SEARCH)

    private fun currentQuery(): OdQuery? {
        val b = baseQuery() ?: return null
        if (!filterable(b)) return b
        val range = OdCatalog.DECADES[decade[b.id] ?: 0].second
        return b.withYears(range?.first, range?.last)
    }

    private fun currentList(): OdList? {
        val q = currentQuery() ?: return null
        if (q.kind == OdQuery.Kind.CONTINUE) return continueList
        return lists.getOrPut(q.id) { OdList(q) }
    }

    private fun meta(t: Tape, q: OdQuery): List<String> {
        val ch = if (q.kind == OdQuery.Kind.CHANNEL) null else channelById[t.channelId]
        return listOf(
            if (t.durationSec > 0) hms(t.durationSec) else "",
            if (t.parts.size > 1) "${t.parts.size} PARTS" else "",
            ch?.let { "CH ${it.number.toString().padStart(2, '0')} ${it.callsign}" } ?: "",
            if (!t.playable) "NOT AVAILABLE" else "",
        )
    }

    private fun rowKey(i: OdItem): String = when (i) {
        is OdItem.TapeRow -> "t:" + i.tape.key
        is OdItem.ChannelLink -> "c:" + i.channel.id
        is OdItem.WrestlerLink -> "w:" + i.wrestler.name
        OdItem.YearFilter -> "y"
        is OdItem.Header -> "h:" + i.text
        OdItem.Divider -> "d"
    }

    /** Recomputes the visible rows when the list or its contents changed, keeping the selected row. */
    private fun syncRows() {
        val list = currentList()
        val id = list?.query?.id ?: ""
        val v = list?.version ?: 0
        if (id == rowsFor && v == rowsVersion) return
        if (rowsFor.isNotEmpty() && rows.isNotEmpty()) {
            rows.getOrNull(sel)?.let { listSel[rowsFor] = rowKey(it) }
            listTopKey[rowsFor] = top
        }
        val out = ArrayList<OdItem>()
        if (list != null) {
            val q = list.query
            if (q.kind == OdQuery.Kind.SEARCH) {
                val words = OdCatalog.words(q.q ?: "")
                if (q.yearFrom == null) {
                    channels.filter { OdCatalog.channelMatches(it, words) }.take(4).forEach { out.add(OdItem.ChannelLink(it)) }
                    wrestlers.orEmpty().filter { w -> words.all { w.name.lowercase(Locale.US).contains(it) } }
                        .take(4).forEach { out.add(OdItem.WrestlerLink(it)) }
                }
            }
            if (filterable(q)) out.add(0, OdItem.YearFilter)
            out.addAll(OdCatalog.layout(list.items, q.kind != OdQuery.Kind.CONTINUE, { meta(it, q) }, list.hasMore))
        }
        val sameList = id == rowsFor
        rows = out
        rowsFor = id
        rowsVersion = v
        val wantKey = listSel[id]
        val found = if (wantKey != null) rows.indexOfFirst { rowKey(it) == wantKey } else -1
        if (!sameList) {
            autoSel = found < 0
            sel = if (found >= 0) found else firstTapeRow()
        } else {
            sel = when {
                autoSel -> firstTapeRow()
                found >= 0 -> found
                else -> sel.coerceIn(0, max(0, rows.lastIndex))
            }
        }
        if (!sameList) top = (listTopKey[id] ?: 0).coerceIn(0, max(0, rows.lastIndex))
        if (rows.getOrNull(sel)?.selectable != true) sel = nextSelectable(sel, 1) ?: nextSelectable(sel, -1) ?: 0
    }

    private fun firstTapeRow(): Int = rows.indexOfFirst { it.selectable && it !is OdItem.YearFilter }.takeIf { it >= 0 }
        ?: rows.indexOfFirst { it.selectable }.coerceAtLeast(0)

    private fun nextSelectable(from: Int, dir: Int): Int? {
        var i = from
        while (i in rows.indices) { if (rows[i].selectable) return i; i += dir }
        return null
    }

    private fun selectedTape(): Tape? {
        if (focus != Focus.LIST) return null
        return (rows.getOrNull(sel) as? OdItem.TapeRow)?.tape
    }

    private fun requestLoad(list: OdList, refresh: Boolean = false) {
        if (list.loading || list.failed) return
        if (!refresh && !list.hasMore) return
        list.loading = true
        if (refresh) list.refreshing = true
        main.post { listener?.onLoadList(list) }
    }

    // ------------------------------------------------------------------ keys

    fun handleKey(keyCode: Int): Boolean {
        val s = section()
        if (message != null || s == null) {
            if (keyCode in setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_GUIDE)) {
                listener?.onCloseOnDemand(); return true
            }
            return keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER
        }
        when (keyCode) {
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE -> { listener?.onCloseOnDemand(); return true }
            KeyEvent.KEYCODE_SEARCH -> { goSearch(); return true }
        }
        // Typing on a keyboard / remote with letters goes straight into Search.
        if (s.kind == OdSection.Kind.SEARCH && focus != Focus.LIST || (s.kind == OdSection.Kind.SEARCH && keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z)) {
            val ch = when (keyCode) {
                in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('A' + (keyCode - KeyEvent.KEYCODE_A)).toString()
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> (keyCode - KeyEvent.KEYCODE_0).toString()
                KeyEvent.KEYCODE_SPACE -> SPACE
                KeyEvent.KEYCODE_DEL -> DEL
                else -> null
            }
            if (ch != null) { typeKey(ch); return true }
        }
        when (focus) {
            Focus.RAIL -> railKey(keyCode)
            Focus.SUB -> if (s.kind == OdSection.Kind.SEARCH) keyboardKey(keyCode) else subKey(keyCode, s)
            Focus.LIST -> listKey(keyCode)
        }.let { if (!it) return false }
        invalidate()
        return true
    }

    private fun isOk(k: Int) = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A
    private fun isBack(k: Int) = k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE || k == KeyEvent.KEYCODE_BUTTON_B

    private fun goSearch() {
        sections.indexOfFirst { it.kind == OdSection.Kind.SEARCH }.takeIf { it >= 0 }?.let { sec = it; focus = Focus.SUB }
        invalidate()
    }

    private fun hasSubColumn(s: OdSection) = s.kind == OdSection.Kind.SEARCH || s.kind == OdSection.Kind.GROUP

    private fun railKey(k: Int): Boolean {
        val s = section() ?: return false
        when {
            k == KeyEvent.KEYCODE_DPAD_UP -> sec = max(0, sec - 1)
            k == KeyEvent.KEYCODE_DPAD_DOWN -> sec = min(sections.lastIndex, sec + 1)
            s.kind == OdSection.Kind.ARCHIVE && (k == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(k)) -> listener?.onOpenArchiveSearch()
            s.kind == OdSection.Kind.LATER && (k == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(k)) -> listener?.onOpenArchiveLater()
            k == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(k) -> focus = if (hasSubColumn(s)) Focus.SUB else Focus.LIST
            isBack(k) -> listener?.onCloseOnDemand()
            k == KeyEvent.KEYCODE_DPAD_LEFT -> Unit
            else -> return false
        }
        return true
    }

    private fun subKey(k: Int, s: OdSection): Boolean {
        val n = s.subs.size
        val i = subIndex(s)
        val page = max(1, subVisible - 1)
        when {
            k == KeyEvent.KEYCODE_DPAD_UP -> subSel[s.title] = max(0, i - 1)
            k == KeyEvent.KEYCODE_DPAD_DOWN -> subSel[s.title] = min(max(0, n - 1), i + 1)
            k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP || k == KeyEvent.KEYCODE_MEDIA_REWIND -> subSel[s.title] = max(0, i - page)
            k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> subSel[s.title] = min(max(0, n - 1), i + page)
            k == KeyEvent.KEYCODE_DPAD_LEFT || isBack(k) -> focus = Focus.RAIL
            k == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(k) -> if (n > 0) focus = Focus.LIST
            else -> return false
        }
        return true
    }

    private fun keyboardKey(k: Int): Boolean {
        val kb = kbRows()
        kbRow = kbRow.coerceIn(0, kb.lastIndex)
        val row = kb[kbRow]
        // column position of each key in the 6-wide grid
        fun startCol(r: List<Key>, idx: Int) = r.take(idx).sumOf { it.span }
        fun keyAt(r: List<Key>, col: Int): Int {
            var c = 0
            r.forEachIndexed { i, key -> if (col < c + key.span) return i; c += key.span }
            return r.lastIndex
        }
        val idx = kbCol.coerceIn(0, row.lastIndex)
        when {
            k == KeyEvent.KEYCODE_DPAD_LEFT -> if (idx == 0) focus = Focus.RAIL else kbCol = idx - 1
            k == KeyEvent.KEYCODE_DPAD_RIGHT -> if (idx == row.lastIndex) { if (rows.any { it.selectable }) focus = Focus.LIST } else kbCol = idx + 1
            k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_DOWN -> {
                val nr = (kbRow + if (k == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
                if (nr in kb.indices) {
                    val col = startCol(row, idx)
                    kbRow = nr; kbCol = keyAt(kb[nr], col)
                }
            }
            isOk(k) -> typeKey(row[idx].label)
            isBack(k) -> focus = Focus.RAIL
            k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> typeKey(SPACE)
            else -> return false
        }
        return true
    }

    private fun typeKey(label: String) {
        query = when (label) {
            SPACE -> if (query.isEmpty() || query.endsWith(" ")) query else "$query "
            DEL -> query.dropLast(1)
            CLEAR -> ""
            VOICE -> { listener?.onVoiceSearch(); query }
            else -> (query + label.lowercase(Locale.US)).take(60)
        }
        // Results as you type, but wait for a short pause so we don't search on every letter.
        main.removeCallbacks(searchRunnable)
        searchTyping = true
        main.postDelayed(searchRunnable, 350)
        invalidate()
    }

    private fun listKey(k: Int): Boolean {
        val s = section() ?: return false
        val item = rows.getOrNull(sel)
        val page = max(1, listVisibleTapes - 1)
        when {
            k == KeyEvent.KEYCODE_DPAD_UP -> moveSel(-1)
            k == KeyEvent.KEYCODE_DPAD_DOWN -> moveSel(1)
            k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP || k == KeyEvent.KEYCODE_MEDIA_REWIND -> repeat(page) { moveSel(-1) }
            k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> repeat(page) { moveSel(1) }
            item == OdItem.YearFilter && (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(k)) -> {
                val b = baseQuery() ?: return true
                val n = OdCatalog.DECADES.size
                val cur = decade[b.id] ?: 0
                if (k == KeyEvent.KEYCODE_DPAD_LEFT && cur == 0) { focus = if (hasSubColumn(s)) Focus.SUB else Focus.RAIL; return true }
                decade[b.id] = (cur + if (k == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1).mod(n)
                autoSel = false
                rowsVersion = -1
                listSel[currentQuery()?.id ?: ""] = "y"
            }
            k == KeyEvent.KEYCODE_DPAD_LEFT || isBack(k) -> focus = if (hasSubColumn(s)) Focus.SUB else Focus.RAIL
            k == KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
            isOk(k) -> activate(item, resume = true)
            k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PLAY -> activate(item, resume = false)
            else -> return false
        }
        return true
    }

    private fun moveSel(d: Int) {
        val n = nextSelectable(sel + d, d) ?: return
        sel = n
        autoSel = false
    }

    private fun activate(item: OdItem?, resume: Boolean) {
        when (item) {
            is OdItem.TapeRow -> listener?.onPlayTape(item.tape, resume)
            is OdItem.ChannelLink -> jumpTo(OdQuery(OdQuery.Kind.CHANNEL, channelId = item.channel.id))
            is OdItem.WrestlerLink -> jumpTo(OdQuery(OdQuery.Kind.WRESTLER, wrestler = item.wrestler.name))
            else -> {
                val l = currentList()
                if (l != null && l.failed) { l.failed = false; requestLoad(l) }
            }
        }
    }

    /** From a search shortcut to that channel or wrestler's own list. */
    private fun jumpTo(q: OdQuery) {
        for ((si, s) in sections.withIndex()) {
            val i = s.subs.indexOfFirst { it.query == q }
            if (i >= 0) { sec = si; subSel[s.title] = i; focus = Focus.LIST; rowsVersion = -1; return }
        }
    }

    // ------------------------------------------------------------------ touch (phones / tablets)

    private var dragAcc = 0f
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { dragAcc = 0f; return true }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val s = section() ?: return true
            fun hit(list: List<Pair<Float, Int>>): Int? = list.lastOrNull { e.y >= it.first }?.second
            when {
                e.x < subX -> hit(railHits)?.let {
                    sec = it; focus = Focus.RAIL
                    if (sections.getOrNull(it)?.kind == OdSection.Kind.ARCHIVE) listener?.onOpenArchiveSearch()
                    if (sections.getOrNull(it)?.kind == OdSection.Kind.LATER) listener?.onOpenArchiveLater()
                }
                e.x < listX && s.kind == OdSection.Kind.SEARCH -> kbHits.firstOrNull { it.first.contains(e.x, e.y) }?.let {
                    kbRow = it.second; kbCol = it.third; focus = Focus.SUB; typeKey(kbRows()[it.second][it.third].label)
                }
                e.x < listX && hasSubColumn(s) -> hit(subHits)?.let { subSel[s.title] = it; focus = Focus.SUB }
                else -> hit(listHits)?.let { i ->
                    if (focus == Focus.LIST && i == sel) {
                        if (rows.getOrNull(i) == OdItem.YearFilter) listKey(KeyEvent.KEYCODE_DPAD_RIGHT) else activate(rows.getOrNull(i), true)
                    } else if (rows.getOrNull(i)?.selectable == true) { sel = i; autoSel = false; focus = Focus.LIST }
                }
            }
            invalidate()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            dragAcc += dy
            val step = 44 * u
            while (abs(dragAcc) >= step) {
                val d = if (dragAcc > 0) 1 else -1
                dragAcc -= d * step
                val x = e1?.x ?: e2.x
                val s = section() ?: break
                when {
                    x < subX -> sec = (sec + d).coerceIn(0, sections.lastIndex)
                    x < listX && s.kind == OdSection.Kind.GROUP -> subSel[s.title] = (subIndex(s) + d).coerceIn(0, max(0, s.subs.lastIndex))
                    x >= listX -> { focus = Focus.LIST; moveSel(d) }
                }
            }
            invalidate()
            return true
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = gestures.onTouchEvent(event)
        if (event.action == MotionEvent.ACTION_UP) performClick()
        return handled || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        main.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ drawing

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean, maxW: Float, align: Paint.Align = Paint.Align.LEFT) {
        if (maxW <= 4f || s.isEmpty()) return
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
        tp.textSize = size; tp.color = color; tp.textAlign = align
        c.drawText(fit(s, maxW), x, y, tp)
    }

    /** Cuts [s] to [maxW] with an ellipsis, using the paint as currently set up. */
    private fun fit(s: String, maxW: Float): String {
        if (tp.measureText(s) <= maxW) return s
        val ell = "…"
        val n = tp.breakText(s, true, (maxW - tp.measureText(ell)).coerceAtLeast(0f), null)
        return s.substring(0, n).trimEnd() + ell
    }

    private fun measure(s: String, size: Float, bold: Boolean): Float {
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
        tp.textSize = size
        return tp.measureText(s)
    }

    private fun box(c: Canvas, l: Float, t: Float, rr: Float, b: Float, color: Int) {
        fill.style = Paint.Style.FILL; fill.color = color
        r.set(l, t, rr, b); c.drawRect(r, fill)
    }

    private fun outline(c: Canvas, l: Float, t: Float, rr: Float, b: Float, color: Int) {
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 3 * u; fill.color = color
        r.set(l, t, rr, b); c.drawRect(r, fill)
        fill.style = Paint.Style.FILL
    }

    private fun fmtCount(n: Int) = "%,d".format(Locale.US, n)

    private fun listTitle(list: OdList?): Pair<String, String> {
        val s = section() ?: return "" to ""
        if (s.kind == OdSection.Kind.ARCHIVE) return "SEARCH ALL OF ARCHIVE.ORG" to ""
        if (s.kind == OdSection.Kind.LATER) return "WATCH LATER" to "${archiveLater?.count() ?: 0} SAVED"
        if (s.kind == OdSection.Kind.SEARCH && list == null) return "SEARCH EVERY TAPE" to ""
        list ?: return "" to ""
        val q = list.query
        val title = when (q.kind) {
            OdQuery.Kind.SEARCH -> "RESULTS FOR “${q.q?.uppercase(Locale.US)}”"
            OdQuery.Kind.CONTINUE -> "CONTINUE WATCHING"
            OdQuery.Kind.NEW -> "JUST ADDED THIS WEEK"
            OdQuery.Kind.CHANNEL -> channelById[q.channelId]?.let { "CH ${it.number.toString().padStart(2, '0')} · ${it.displayName().uppercase(Locale.US)}" } ?: ""
            OdQuery.Kind.WRESTLER -> "FEATURING ${q.wrestler?.uppercase(Locale.US)}"
            OdQuery.Kind.YEAR -> "TAPES FROM ${q.yearFrom}"
        }
        val shown = list.items.size
        val count = when {
            shown > 0 -> "${fmtCount(shown)}${if (list.hasMore) "+" else ""} TAPE${if (shown == 1 && !list.hasMore) "" else "S"}"
            list.loading || list.hasMore -> ""
            else -> ""
        }
        return title to count
    }

    @android.annotation.SuppressLint("DrawAllocation") // a few label strings per frame; one redraw per keypress
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = min(h / 720f, w / 1280f)
        val pad = 32 * u
        canvas.drawColor(deep)
        box(canvas, 0f, 0f, w, 70 * u, navy)
        box(canvas, 0f, 70 * u, w, 73 * u, yellow)
        text(canvas, "SLAMVISION", pad, 48 * u, 34 * u, yellow, true, w / 3)
        text(canvas, "ON DEMAND", pad + measure("SLAMVISION", 34 * u, true) + 14 * u, 47 * u, 22 * u, Color.WHITE, false, w / 4)

        val msg = message
        val s = section()
        if (msg != null || s == null) {
            text(canvas, msg ?: "", w / 2, h / 2, 30 * u, yellow, true, w - 2 * pad, Paint.Align.CENTER)
            return
        }

        val typing = searchTyping && s.kind == OdSection.Kind.SEARCH
        if (!typing) syncRows()
        val list = if (typing) null else currentList()

        // breadcrumb
        val crumb = listOfNotNull(
            s.title,
            if (s.kind == OdSection.Kind.GROUP) s.subs.getOrNull(subIndex(s))?.label?.uppercase(Locale.US) else null,
        ).joinToString("  ›  ")
        text(canvas, crumb, w - pad, 46 * u, 18 * u, dim, false, w / 2, Paint.Align.RIGHT)

        bodyTop = 88 * u
        val footerH = 80 * u
        bodyBottom = h - footerH
        railX = pad
        subX = pad + 232 * u
        listX = if (hasSubColumn(s)) subX + 322 * u else subX
        drawRail(canvas)
        if (s.kind == OdSection.Kind.SEARCH) drawKeyboard(canvas, subX, listX - 12 * u)
        else if (s.kind == OdSection.Kind.GROUP) drawSubs(canvas, s, subX, listX - 12 * u)
        drawList(canvas, list, listX, w - pad)
        drawFooter(canvas, w, h, pad)
    }

    private fun drawRail(c: Canvas) {
        railHits.clear()
        val x0 = railX; val x1 = subX - 12 * u
        val rh = 50 * u
        var y = bodyTop
        sections.forEachIndexed { i, s ->
            railHits.add(y to i)
            val selected = i == sec
            val focused = selected && focus == Focus.RAIL
            if (focused) box(c, x0, y, x1, y + rh - 6 * u, yellow)
            else if (selected) box(c, x0, y, x1, y + rh - 6 * u, blue)
            val color = when { focused -> navy; selected -> Color.WHITE; else -> dim }
            val label = s.title
            text(c, label, x0 + 14 * u, y + rh * 0.62f, 20 * u, color, selected, x1 - x0 - 24 * u)
            y += rh
        }
    }

    private fun drawSubs(c: Canvas, s: OdSection, x0: Float, x1: Float) {
        subHits.clear()
        box(c, x0, bodyTop, x1, bodyBottom, panel)
        if (s.subs.isEmpty()) {
            text(c, s.emptyText, (x0 + x1) / 2, bodyTop + 60 * u, 18 * u, dim, true, x1 - x0, Paint.Align.CENTER)
            return
        }
        subRowH = 42 * u
        subVisible = max(1, ((bodyBottom - bodyTop - 8 * u) / subRowH).toInt())
        val i = subIndex(s)
        var t = (subTop[s.title] ?: 0)
        if (i < t) t = i
        if (i >= t + subVisible) t = i - subVisible + 1
        t = t.coerceIn(0, max(0, s.subs.size - subVisible))
        subTop[s.title] = t
        val focused = focus == Focus.SUB
        for (vi in 0 until subVisible) {
            val idx = t + vi
            val sub = s.subs.getOrNull(idx) ?: break
            val y = bodyTop + 4 * u + vi * subRowH
            subHits.add(y to idx)
            val isSel = idx == i
            if (isSel && focused) box(c, x0 + 4 * u, y, x1 - 4 * u, y + subRowH - 4 * u, yellow)
            else if (isSel) box(c, x0 + 4 * u, y, x1 - 4 * u, y + subRowH - 4 * u, blue)
            val main = if (isSel && focused) navy else if (isSel) Color.WHITE else Color.WHITE
            val sub2 = if (isSel && focused) navy else dim
            var tx = x0 + 14 * u
            if (sub.badge.isNotEmpty()) {
                text(c, sub.badge, tx, y + subRowH * 0.62f, 17 * u, if (isSel && focused) navy else yellow, true, 40 * u)
                tx += 38 * u
            }
            val countStr = if (sub.count > 0) fmtCount(sub.count) else ""
            val cw = if (countStr.isEmpty()) 0f else measure(countStr, 15 * u, false) + 12 * u
            text(c, sub.label.uppercase(Locale.US), tx, y + subRowH * 0.62f, 17 * u, main, isSel, x1 - tx - cw - 12 * u)
            if (countStr.isNotEmpty()) text(c, countStr, x1 - 14 * u, y + subRowH * 0.62f, 15 * u, sub2, false, cw, Paint.Align.RIGHT)
        }
        if (t > 0) text(c, "▲", (x0 + x1) / 2, bodyTop - 2 * u, 12 * u, yellow, true, 40 * u, Paint.Align.CENTER)
        if (t + subVisible < s.subs.size) text(c, "▼", (x0 + x1) / 2, bodyBottom + 14 * u, 12 * u, yellow, true, 40 * u, Paint.Align.CENTER)
    }

    private fun drawKeyboard(c: Canvas, x0: Float, x1: Float) {
        kbHits.clear()
        box(c, x0, bodyTop, x1, bodyBottom, panel)
        // query box
        box(c, x0 + 8 * u, bodyTop + 8 * u, x1 - 8 * u, bodyTop + 56 * u, Color.BLACK)
        val shown = if (query.isEmpty()) "TYPE A NAME…" else query.uppercase(Locale.US) + "_"
        text(c, shown, x0 + 20 * u, bodyTop + 41 * u, 22 * u, if (query.isEmpty()) faint else Color.WHITE, query.isNotEmpty(), x1 - x0 - 40 * u)
        val kb = kbRows()
        val gx = x0 + 8 * u
        val cell = (x1 - x0 - 16 * u) / 6f
        val kh = 44 * u
        var y = bodyTop + 66 * u
        val focused = focus == Focus.SUB
        kb.forEachIndexed { ri, row ->
            var cx = gx
            row.forEachIndexed { ci, key ->
                val kw = cell * key.span
                val isSel = focused && ri == kbRow && ci == kbCol.coerceIn(0, row.lastIndex)
                val rr = RectF(cx + 2 * u, y + 2 * u, cx + kw - 2 * u, y + kh - 2 * u)
                kbHits.add(Triple(rr, ri, ci))
                box(c, rr.left, rr.top, rr.right, rr.bottom, if (isSel) yellow else if (key.span > 1) blue else navy)
                text(c, key.label, rr.centerX(), rr.centerY() + 7 * u, if (key.span > 1) 16 * u else 20 * u,
                    if (isSel) navy else Color.WHITE, true, rr.width() - 4 * u, Paint.Align.CENTER)
                cx += kw
            }
            y += kh
        }
        text(c, "WRESTLERS · SHOWS · PROMOTIONS · YEARS", (x0 + x1) / 2, y + 26 * u, 14 * u, dim, false, x1 - x0 - 16 * u, Paint.Align.CENTER)
    }

    private fun itemHeight(i: OdItem): Float = when (i) {
        is OdItem.Header -> 36 * u
        OdItem.Divider -> 14 * u
        is OdItem.TapeRow -> 66 * u
        is OdItem.ChannelLink, is OdItem.WrestlerLink -> 46 * u
        OdItem.YearFilter -> 46 * u
    }

    private fun drawList(c: Canvas, list: OdList?, x0: Float, x1: Float) {
        listHits.clear()
        val (title, count) = listTitle(list)
        val cw = if (count.isEmpty()) 0f else measure(count, 17 * u, false) + 16 * u
        text(c, title, x0, bodyTop + 22 * u, 22 * u, Color.WHITE, true, x1 - x0 - cw)
        if (count.isNotEmpty()) text(c, count, x1, bodyTop + 22 * u, 17 * u, yellow, false, cw, Paint.Align.RIGHT)
        val areaTop = bodyTop + 38 * u
        val s = section() ?: return

        if (list == null) {
            val lines = if (s.kind == OdSection.Kind.SEARCH) listOf(
                if (searchTyping) "SEARCHING…" else if (query.trim().length == 1) "KEEP TYPING…" else "SEARCHES EVERY TAPE ON ALL ${channels.size} CHANNELS.",
                "TRY A WRESTLER (MISAWA), A SHOW (STARRCADE),",
                "A PROMOTION (ECW) OR A YEAR (1995).",
                if (voiceAvailable) "OR PICK VOICE SEARCH AND SAY IT." else "",
            ) else if (s.kind == OdSection.Kind.LATER) listOf("PRESS OK TO OPEN YOUR SAVED ARCHIVE.ORG TITLES") +
                archiveLater?.all().orEmpty().take(8).map { "·  " + it.title.uppercase(Locale.US) }
            else if (s.kind == OdSection.Kind.ARCHIVE) listOf(
                "PRESS OK TO SEARCH ARCHIVE.ORG",
                "ANY WRESTLER, SHOW OR PROMOTION ON ARCHIVE.ORG,",
                "WATCHED RIGHT HERE. NOTHING IS ADDED TO A CHANNEL.",
                "TRY HULK HOGAN, WCW OR WRESTLING 1985.",
            ) else listOf("")
            lines.forEachIndexed { i, l -> text(c, l, x0, areaTop + 40 * u + i * 32 * u, 19 * u, if (i == 0) yellow else dim, i == 0, x1 - x0) }
            return
        }

        val avail = bodyBottom - areaTop
        listVisibleTapes = max(1, (avail / (60 * u)).toInt())
        // keep the selected row (and the header above it) on screen
        if (sel < top) top = sel
        if (sel > 0 && sel == top && rows.getOrNull(sel - 1) is OdItem.Header) top = sel - 1
        while (top < sel) {
            var hsum = 0f
            for (i in top..sel) hsum += itemHeight(rows[i])
            if (hsum <= avail) break
            top++
        }
        top = top.coerceIn(0, max(0, rows.lastIndex))

        val listFocused = focus == Focus.LIST
        var y = areaTop
        var lastShown = top - 1
        for (i in top until rows.size) {
            val item = rows[i]
            val ih = itemHeight(item)
            if (y + ih > bodyBottom + 1) break
            listHits.add(y to i)
            val isSel = i == sel && listFocused
            val isSelDim = i == sel && !listFocused
            when (item) {
                is OdItem.Header -> {
                    val cwid = measure(item.count, 14 * u, false) + 10 * u
                    text(c, item.text, x0 + 4 * u, y + 26 * u, 17 * u, yellow, true, x1 - x0 - cwid - 12 * u)
                    text(c, item.count, x1 - 4 * u, y + 26 * u, 14 * u, dim, false, cwid, Paint.Align.RIGHT)
                    box(c, x0, y + ih - 3 * u, x1, y + ih - 2 * u, faint)
                }
                OdItem.Divider -> box(c, x0, y + ih / 2, x1, y + ih / 2 + 1 * u, faint)
                OdItem.YearFilter -> {
                    val b = baseQuery()
                    val d = OdCatalog.DECADES[decade[b?.id ?: ""] ?: 0].first
                    if (isSel) box(c, x0, y + 4 * u, x1, y + ih - 4 * u, yellow)
                    else if (isSelDim) box(c, x0, y + 4 * u, x1, y + ih - 4 * u, blue)
                    text(c, "YEARS", x0 + 18 * u, y + ih * 0.64f, 16 * u, if (isSel) navy else dim, true, 80 * u)
                    text(c, if (isSel) "◀  $d  ▶" else d, x0 + 100 * u, y + ih * 0.64f, 18 * u, if (isSel) navy else Color.WHITE, true, 220 * u)
                    if (isSel) text(c, "◀ ▶ CHANGE", x1 - 14 * u, y + ih * 0.64f, 14 * u, navy, false, 200 * u, Paint.Align.RIGHT)
                }
                is OdItem.ChannelLink, is OdItem.WrestlerLink -> {
                    if (isSel) box(c, x0, y + 3 * u, x1, y + ih - 3 * u, yellow)
                    else if (isSelDim) box(c, x0, y + 3 * u, x1, y + ih - 3 * u, blue)
                    val (kind, name, n) = when (item) {
                        is OdItem.ChannelLink -> Triple("CHANNEL", "CH ${item.channel.number.toString().padStart(2, '0')} · ${item.channel.displayName().uppercase(Locale.US)}", item.channel.count)
                        is OdItem.WrestlerLink -> Triple("WRESTLER", item.wrestler.name.uppercase(Locale.US), item.wrestler.tapes)
                        else -> Triple("", "", 0)
                    }
                    text(c, kind, x0 + 18 * u, y + ih * 0.64f, 14 * u, if (isSel) navy else cyan, true, 100 * u)
                    text(c, "$name  ›", x0 + 118 * u, y + ih * 0.64f, 18 * u, if (isSel) navy else Color.WHITE, true, x1 - x0 - 230 * u)
                    if (n > 0) text(c, "${fmtCount(n)} TAPES", x1 - 14 * u, y + ih * 0.64f, 14 * u, if (isSel) navy else dim, false, 120 * u, Paint.Align.RIGHT)
                }
                is OdItem.TapeRow -> {
                    val t = item.tape
                    if (isSel) box(c, x0, y + 3 * u, x1, y + ih - 3 * u, yellow)
                    else if (isSelDim) box(c, x0, y + 3 * u, x1, y + ih - 3 * u, blue)
                    val bm = bookmarks?.get(t.key) ?: 0
                    val right = if (bm > 0) "RESUME ${hms(bm.toDouble())}" else ""
                    val rw = if (right.isEmpty()) 0f else measure(right, 14 * u, true) + 16 * u
                    val inset = 14 * u
                    val main = if (isSel) navy else if (!t.playable) faint else Color.WHITE
                    text(c, item.primary, x0 + inset, y + 28 * u, 20 * u, main, true, x1 - x0 - inset - 14 * u - rw)
                    text(c, item.secondary, x0 + inset, y + 50 * u, 15 * u, if (isSel) navy else dim, false, x1 - x0 - inset - 14 * u)
                    if (right.isNotEmpty()) text(c, right, x1 - 14 * u, y + 28 * u, 14 * u, if (isSel) navy else red, true, rw, Paint.Align.RIGHT)
                    if (bm > 0 && t.durationSec > 0) {
                        val bx0 = x0 + inset; val bx1 = x1 - 14 * u
                        box(c, bx0, y + ih - 8 * u, bx1, y + ih - 5 * u, navy)
                        box(c, bx0, y + ih - 8 * u, bx0 + (bx1 - bx0) * min(1f, (bm / t.durationSec).toFloat()), y + ih - 5 * u, yellow)
                    }
                }
            }
            lastShown = i
            y += ih
        }

        val tapes = list.items.size
        when {
            tapes == 0 && (list.loading || list.hasMore) && !list.failed ->
                text(c, if (list.query.kind == OdQuery.Kind.YEAR) "LOADING… BIG SHELF, THIS CAN TAKE A FEW SECONDS" else "LOADING TAPES…",
                    x0, y + 40 * u, 19 * u, yellow, true, x1 - x0)
            list.failed -> text(c, "COULDN'T LOAD · PRESS OK TO TRY AGAIN", x0, y + 40 * u, 19 * u, red, true, x1 - x0)
            tapes == 0 -> text(c, when (list.query.kind) {
                OdQuery.Kind.SEARCH -> "NOTHING MATCHES. TRY ONE WORD, LIKE A LAST NAME."
                OdQuery.Kind.CONTINUE -> "NOTHING HALF-WATCHED"
                else -> if (list.query.yearFrom != null) "NO TAPES FROM THOSE YEARS HERE" else "NO TAPES HERE YET"
            }, x0, y + 40 * u, 19 * u, dim, true, x1 - x0)
            list.loading && list.refreshing && tapes > 0 ->
                text(c, "UPDATING…", x0 + 14 * u, y + 30 * u, 16 * u, dim, true, x1 - x0)
            list.loading && lastShown >= rows.lastIndex -> text(c, "LOADING MORE…", x0 + 14 * u, y + 30 * u, 16 * u, dim, true, x1 - x0)
        }
        if (top > 0) text(c, "▲", x1 - 8 * u, areaTop - 2 * u, 12 * u, yellow, true, 30 * u, Paint.Align.CENTER)
        if (lastShown < rows.lastIndex || list.hasMore) text(c, "▼", x1 - 8 * u, bodyBottom + 14 * u, 12 * u, yellow, true, 30 * u, Paint.Align.CENTER)

        // Cached or stale lists refresh in the background; otherwise fetch the next page as you near the bottom.
        val scanCap = list.mustMatch.isEmpty() || list.pagesScanned < 40
        val stale = list.fetchedAt > 0 && System.currentTimeMillis() - list.fetchedAt > OdLoader.STALE_MS
        if (!list.loading && !list.failed && !list.query.isLocal &&
            (list.needsRefresh || (stale && tapes > 0))
        ) {
            requestLoad(list, refresh = true)
        } else if (list.hasMore && !list.loading && !list.failed && scanCap &&
            (tapes == 0 || lastShown >= rows.size - 8 || sel >= rows.size - 10)
        ) {
            requestLoad(list)
        }
    }

    private fun drawFooter(c: Canvas, w: Float, h: Float, pad: Float) {
        val y0 = h - 80 * u
        box(c, 0f, y0, w, h, navy)
        box(c, 0f, y0, w, y0 + 2 * u, blue)
        val s = section() ?: return
        val t = selectedTape()
        if (t != null) {
            val ch = channelById[t.channelId]?.let { "CH ${it.number} ${it.displayName()}".uppercase(Locale.US) } ?: ""
            val line1 = listOf(t.title, t.episode).filter { it.isNotBlank() }.distinct().joinToString("  ·  ")
            text(c, line1, pad, y0 + 30 * u, 19 * u, Color.WHITE, true, w - 2 * pad)
            val feat = if (t.wrestlers.isNotEmpty()) "FEATURING " + t.wrestlers.joinToString(" · ").uppercase(Locale.US) else ch
            text(c, feat, pad, y0 + 54 * u, 15 * u, dim, false, w * 0.62f)
        }
        val hint = when (focus) {
            Focus.RAIL -> when (s.kind) {
                OdSection.Kind.ARCHIVE -> "▲▼ CHOOSE  ·  OK SEARCH ARCHIVE.ORG  ·  BACK LIVE TV"
                OdSection.Kind.LATER -> "▲▼ CHOOSE  ·  OK OPEN WATCH LATER  ·  BACK LIVE TV"
                else -> "▲▼ CHOOSE  ·  ▶ OPEN  ·  BACK LIVE TV"
            }
            Focus.SUB -> if (s.kind == OdSection.Kind.SEARCH) "OK TYPE  ·  ▶ RESULTS  ·  BACK MENU" else "▲▼ CHOOSE  ·  ▶ TAPES  ·  CH+/− PAGE  ·  BACK MENU"
            Focus.LIST -> when {
                t != null && (bookmarks?.get(t.key) ?: 0) > 0 -> "OK RESUME  ·  PLAY/PAUSE START OVER  ·  CH+/− PAGE  ·  BACK"
                t != null -> "OK PLAY  ·  ▲▼ BROWSE  ·  CH+/− PAGE  ·  BACK"
                else -> "OK SELECT  ·  ▲▼ BROWSE  ·  BACK"
            }
        }
        text(c, hint, w - pad, if (t != null) y0 + 54 * u else y0 + 46 * u, 15 * u, cyan, false, if (t != null) w * 0.36f else w - 2 * pad, Paint.Align.RIGHT)
    }
}
