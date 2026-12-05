package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.math.max
import kotlin.math.min

/**
 * Search Archive.org & Watch, built for a TV remote. Watch only: nothing here adds or changes a channel.
 *   results  — search box (system keyboard, its mic works) + VOICE SEARCH, starter searches, then a poster grid
 *   saved    — the same grid showing this TV's Watch later list (On Demand › WATCH LATER)
 *   details  — poster, year, length, about; ▶ PLAY and + WATCH LATER; seasons and episodes for a series
 * BACK steps back one screen: details -> results -> On Demand.
 */
@android.annotation.SuppressLint("ViewConstructor") // built in code with the app's thread pool, never from XML
class ArchiveSearchView(context: Context, private val io: Executor) : FrameLayout(context) {

    interface Listener {
        fun onArchivePlay(item: ArchiveItem, episode: ArchiveEpisode?)
        fun onArchiveClose()
        fun onArchiveVoice()
    }

    private enum class Focus { INPUT, VOICE, CHIPS, GRID, ACTIONS, SEASONS, EPISODES, NONE }

    var listener: Listener? = null
    /** Site calls; swapped for saved data in tests. They run on [io]. */
    var searchFn: (String, Int) -> ArchivePage = ArchiveApi::search
    var itemFn: (String) -> ArchiveItem = ArchiveApi::item
    var watchLater: ArchiveWatchLater? = null
    /** Starter searches, from the site (same list built in). */
    var shortcuts: List<String> = ArchiveApi.DEFAULT_SHORTCUTS
        set(v) { field = v.ifEmpty { ArchiveApi.DEFAULT_SHORTCUTS }; chipSel = chipSel.coerceIn(0, field.lastIndex); invalidate() }
    var voiceAvailable = false
        set(v) { field = v; requestLayout(); invalidate() }

    private val main = Handler(Looper.getMainLooper())
    private val posters = PosterCache(io) { invalidate() }
    private val input = EditText(context)

    // search results
    private var query = ""
    private var hits: List<ArchiveHit> = emptyList()
    private var page = 0
    private var more = false
    private var loading = false
    private var error: String? = null
    private var searchToken = 0
    // Watch later (saved) mode shows this TV's list in the same grid
    private var savedMode = false
    private var saved: List<ArchiveHit> = emptyList()
    private var sel = 0
    private var topRow = 0
    private var chipSel = 0

    // details
    private var detailsOpen = false
    private var detailHit: ArchiveHit? = null
    private var item: ArchiveItem? = null
    private var itemError: String? = null
    private var seasons: List<ArchiveSeason> = emptyList()
    private var seasonSel = 0
    private var epSel = 0
    private var epTop = 0
    private var actionSel = 0 // 0 PLAY, 1 WATCH LATER
    private var itemToken = 0

    private var focus = Focus.INPUT

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val src = Rect()
    private val navy = Color.rgb(0, 17, 68)
    private val deep = Color.rgb(0, 10, 40)
    private val panel = Color.rgb(6, 22, 70)
    private val blue = Color.rgb(0, 34, 136)
    private val yellow = Color.rgb(250, 204, 21)
    private val dim = Color.rgb(159, 179, 217)
    private val faint = Color.rgb(90, 110, 160)
    private val cyan = Color.rgb(143, 211, 255)
    private val red = Color.rgb(239, 68, 68)
    private var u = 1f
    private val cols = 6
    private var visRows = 2

    // touch hit areas, refreshed every frame
    private val cardHits = ArrayList<Pair<RectF, Int>>()
    private val chipHits = ArrayList<Pair<RectF, Int>>()
    private val actionHits = ArrayList<Pair<RectF, Int>>()
    private val seasonHits = ArrayList<Pair<RectF, Int>>()
    private val epHits = ArrayList<Pair<RectF, Int>>()
    private var voiceRect = RectF()

    init {
        setWillNotDraw(false)
        isFocusable = true
        isFocusableInTouchMode = true
        descendantFocusability = FOCUS_BEFORE_DESCENDANTS
        input.setSingleLine(true)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        input.hint = "Type a wrestler, show or promotion…"
        input.setTextColor(Color.WHITE)
        input.setHintTextColor(faint)
        input.setBackgroundColor(Color.BLACK)
        input.typeface = Fonts.bold(context)
        input.gravity = Gravity.CENTER_VERTICAL
        input.setOnEditorActionListener { _, actionId, ev ->
            val enter = ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO || enter) {
                submit(); true
            } else false
        }
        addView(input, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun shown(): List<ArchiveHit> = if (savedMode) saved else hits

    // ------------------------------------------------------------------ open / search

    /** Opens the search (or, with [savedList], this TV's Watch later list). */
    fun show(savedList: Boolean = false) {
        visibility = VISIBLE
        if (savedList != savedMode || savedList) {
            savedMode = savedList
            if (savedList) saved = watchLater?.all().orEmpty()
            detailsOpen = false
            input.visibility = VISIBLE
            sel = 0; topRow = 0
        }
        when {
            detailsOpen -> focusDetails()
            shown().isNotEmpty() -> setFocus(Focus.GRID)
            savedMode -> setFocus(Focus.CHIPS)
            else -> setFocus(Focus.INPUT)
        }
        invalidate()
    }

    internal fun debugHits() = shown().size
    internal fun debugDetailsOpen() = detailsOpen
    internal fun debugFocus() = focus.name
    internal fun debugError() = error ?: itemError
    internal fun debugSeasons() = seasons
    internal fun debugSavedMode() = savedMode
    internal fun debugQuery() = query

    /** Back from a video: the details screen it was started from. */
    fun showDetails() {
        visibility = VISIBLE
        if (detailsOpen) focusDetails() else show(savedMode)
        invalidate()
    }

    /** Voice result, a starter search (or a test): search for it straight away. */
    fun search(q: String) {
        input.setText(q)
        input.setSelection(input.text.length)
        submit()
    }

    private fun submit() {
        val q = input.text.toString().trim()
        if (q.isEmpty()) return
        hideKeyboard()
        savedMode = false
        query = q
        hits = emptyList()
        page = 0
        more = false
        error = null
        sel = 0
        topRow = 0
        detailsOpen = false
        input.visibility = VISIBLE
        loading = false
        loadPage(1)
        setFocus(Focus.GRID)
        invalidate()
    }

    private fun loadPage(p: Int) {
        if (loading) return
        loading = true
        val token = ++searchToken
        val q = query
        io.execute {
            val res = runCatching { searchFn(q, p) }
            main.post {
                if (token != searchToken) return@post
                loading = false
                res.onSuccess { pg ->
                    val seen = hits.map { it.id }.toHashSet()
                    hits = hits + pg.results.filter { seen.add(it.id) }
                    page = pg.page
                    more = pg.more && pg.results.isNotEmpty()
                    error = null
                }.onFailure { error = it.message ?: ArchiveApi.NOT_ANSWERING }
                if (!savedMode && focus == Focus.GRID && hits.isEmpty()) setFocus(Focus.INPUT)
                invalidate()
            }
        }
    }

    private fun openDetails(h: ArchiveHit) {
        detailsOpen = true
        input.visibility = INVISIBLE
        detailHit = h
        item = null
        itemError = null
        seasons = emptyList()
        seasonSel = 0; epSel = 0; epTop = 0; actionSel = 0
        setFocus(Focus.NONE)
        val token = ++itemToken
        io.execute {
            val res = runCatching { itemFn(h.id) }
            main.post {
                if (token != itemToken || !detailsOpen) return@post
                res.onSuccess { it2 ->
                    item = it2
                    seasons = ArchiveApi.seasons(it2.episodes)
                    focusDetails()
                }.onFailure { itemError = it.message ?: ArchiveApi.NOT_ANSWERING }
                invalidate()
            }
        }
        invalidate()
    }

    private fun focusDetails() {
        val it2 = item
        focus = if (it2 == null || !it2.hit.playable) Focus.NONE else Focus.ACTIONS
        requestFocus()
    }

    private fun closeDetails() {
        detailsOpen = false
        itemToken++
        input.visibility = VISIBLE
        if (savedMode) {
            // something may have been removed from the list
            saved = watchLater?.all().orEmpty()
            sel = sel.coerceIn(0, max(0, saved.lastIndex))
        }
        setFocus(when {
            shown().isNotEmpty() -> Focus.GRID
            savedMode -> Focus.CHIPS
            else -> Focus.INPUT
        })
        invalidate()
    }

    private fun setFocus(f: Focus) {
        focus = f
        if (f == Focus.INPUT) input.requestFocus()
        else { hideKeyboard(); requestFocus() }
        invalidate()
    }

    private fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun showKeyboard() {
        input.requestFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    /** The picked season's episodes; empty for a single video (it plays from ▶ PLAY). */
    private fun episodeRows(): List<ArchiveEpisode> {
        val it2 = item ?: return emptyList()
        if (!it2.hit.playable || seasons.isEmpty()) return emptyList()
        return seasons[seasonSel.coerceIn(0, seasons.lastIndex)].episodes
    }

    private fun play(episode: ArchiveEpisode?) {
        val it2 = item ?: return
        listener?.onArchivePlay(it2, episode)
    }

    /** ▶ PLAY: the single video, or the first episode of the picked season. */
    private fun playFirst() = play(episodeRows().firstOrNull())

    private fun toggleLater() {
        val h = item?.hit ?: detailHit ?: return
        watchLater?.toggle(h.copy(synopsis = ""))
    }

    private fun isSaved(id: String) = watchLater?.has(id) == true

    // ------------------------------------------------------------------ keys

    private fun isOk(k: Int) = k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_BUTTON_A
    private fun isBack(k: Int) = k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE || k == KeyEvent.KEYCODE_BUTTON_B

    /** Key down from the activity. false = let the focused search box have it (typing, OK opens the keyboard). */
    fun handleKey(k: Int, event: KeyEvent): Boolean {
        val first = event.repeatCount == 0
        if (detailsOpen) { detailsKey(k, first); invalidate(); return true }
        when (focus) {
            Focus.INPUT -> when {
                k == KeyEvent.KEYCODE_DPAD_DOWN -> setFocus(Focus.CHIPS)
                k == KeyEvent.KEYCODE_DPAD_UP -> Unit
                k == KeyEvent.KEYCODE_DPAD_RIGHT && input.selectionEnd.let { it < 0 || it >= input.text.length } && voiceAvailable -> setFocus(Focus.VOICE)
                isBack(k) -> if (first) { hideKeyboard(); listener?.onArchiveClose() }
                k == KeyEvent.KEYCODE_SEARCH || k == KeyEvent.KEYCODE_VOICE_ASSIST -> if (first && voiceAvailable) listener?.onArchiveVoice()
                k == KeyEvent.KEYCODE_MENU -> if (first) submit()
                isOk(k) && k != KeyEvent.KEYCODE_ENTER -> if (first) showKeyboard()
                else -> return false
            }
            Focus.VOICE -> when {
                k == KeyEvent.KEYCODE_DPAD_LEFT -> setFocus(Focus.INPUT)
                k == KeyEvent.KEYCODE_DPAD_DOWN -> setFocus(Focus.CHIPS)
                isOk(k) -> if (first) listener?.onArchiveVoice()
                isBack(k) -> if (first) listener?.onArchiveClose()
                k == KeyEvent.KEYCODE_DPAD_UP || k == KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
                else -> return false
            }
            Focus.CHIPS -> when {
                k == KeyEvent.KEYCODE_DPAD_LEFT -> chipSel = max(0, chipSel - 1)
                k == KeyEvent.KEYCODE_DPAD_RIGHT -> chipSel = min(shortcuts.lastIndex, chipSel + 1)
                k == KeyEvent.KEYCODE_DPAD_UP -> setFocus(Focus.INPUT)
                k == KeyEvent.KEYCODE_DPAD_DOWN -> if (shown().isNotEmpty()) setFocus(Focus.GRID)
                isOk(k) -> if (first) shortcuts.getOrNull(chipSel)?.let { search(it) }
                isBack(k) -> if (first) listener?.onArchiveClose()
                k == KeyEvent.KEYCODE_MENU -> if (first) setFocus(Focus.INPUT)
            }
            else -> gridKey(k, first)
        }
        invalidate()
        return true
    }

    private fun gridKey(k: Int, first: Boolean) {
        val list = shown()
        val n = list.size
        when {
            k == KeyEvent.KEYCODE_DPAD_LEFT -> if (sel % cols > 0) sel--
            k == KeyEvent.KEYCODE_DPAD_RIGHT -> if (sel % cols < cols - 1 && sel + 1 < n) sel++
            k == KeyEvent.KEYCODE_DPAD_UP -> if (sel >= cols) sel -= cols else setFocus(Focus.CHIPS)
            k == KeyEvent.KEYCODE_DPAD_DOWN -> if (sel + cols < n) sel += cols else if (sel / cols < (n - 1) / cols) sel = n - 1
            k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN -> sel = min(max(0, n - 1), sel + cols * visRows)
            k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP -> sel = max(0, sel - cols * visRows)
            isOk(k) || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (first) list.getOrNull(sel)?.let { openDetails(it) } ?: run {
                if (!savedMode && error != null && !loading) { error = null; loadPage(page + 1) }
            }
            k == KeyEvent.KEYCODE_MENU -> if (first) setFocus(Focus.INPUT)
            isBack(k) -> if (first) listener?.onArchiveClose()
        }
    }

    private fun detailsKey(k: Int, first: Boolean) {
        val rows = episodeRows()
        when {
            isBack(k) -> if (first) closeDetails()
            k == KeyEvent.KEYCODE_MENU -> if (first) { closeDetails(); setFocus(Focus.INPUT) }
            focus == Focus.ACTIONS -> when {
                k == KeyEvent.KEYCODE_DPAD_LEFT -> actionSel = 0
                k == KeyEvent.KEYCODE_DPAD_RIGHT -> actionSel = 1
                k == KeyEvent.KEYCODE_DPAD_DOWN -> when {
                    seasons.size > 1 -> focus = Focus.SEASONS
                    rows.isNotEmpty() -> focus = Focus.EPISODES
                }
                isOk(k) -> if (first) { if (actionSel == 0) playFirst() else toggleLater() }
                k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PLAY -> if (first) playFirst()
            }
            focus == Focus.SEASONS -> when {
                k == KeyEvent.KEYCODE_DPAD_UP -> if (seasonSel > 0) { seasonSel--; epSel = 0; epTop = 0 } else focus = Focus.ACTIONS
                k == KeyEvent.KEYCODE_DPAD_DOWN -> if (seasonSel < seasons.lastIndex) { seasonSel++; epSel = 0; epTop = 0 }
                k == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(k) -> if (rows.isNotEmpty()) focus = Focus.EPISODES
            }
            focus == Focus.EPISODES -> when {
                k == KeyEvent.KEYCODE_DPAD_UP -> if (epSel > 0) epSel-- else focus = Focus.ACTIONS
                k == KeyEvent.KEYCODE_DPAD_DOWN -> epSel = min(max(0, rows.lastIndex), epSel + 1)
                k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN -> epSel = min(max(0, rows.lastIndex), epSel + 6)
                k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP -> epSel = max(0, epSel - 6)
                k == KeyEvent.KEYCODE_DPAD_LEFT -> if (seasons.size > 1) focus = Focus.SEASONS
                isOk(k) || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PLAY -> if (first) rows.getOrNull(epSel)?.let { play(it) }
            }
        }
    }

    // ------------------------------------------------------------------ touch (phones / tablets)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true
        val x = event.x; val y = event.y
        if (detailsOpen) {
            actionHits.firstOrNull { it.first.contains(x, y) }?.let { actionSel = it.second; focus = Focus.ACTIONS; if (it.second == 0) playFirst() else toggleLater() }
            seasonHits.firstOrNull { it.first.contains(x, y) }?.let { seasonSel = it.second; epSel = 0; epTop = 0; focus = Focus.SEASONS }
            epHits.firstOrNull { it.first.contains(x, y) }?.let { epSel = it.second; focus = Focus.EPISODES; episodeRows().getOrNull(it.second)?.let(::play) }
        } else {
            if (voiceAvailable && voiceRect.contains(x, y)) listener?.onArchiveVoice()
            chipHits.firstOrNull { it.first.contains(x, y) }?.let { chipSel = it.second; shortcuts.getOrNull(it.second)?.let(::search) }
            cardHits.firstOrNull { it.first.contains(x, y) }?.let { sel = it.second; shown().getOrNull(it.second)?.let(::openDetails) }
        }
        invalidate()
        performClick()
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onDetachedFromWindow() {
        main.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    // ------------------------------------------------------------------ layout + drawing

    private fun uFor(w: Int, h: Int) = min(h / 720f, w / 1280f).coerceAtLeast(0.2f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val uu = uFor(w, h)
        val lp = input.layoutParams as LayoutParams
        lp.leftMargin = (32 * uu).toInt()
        lp.topMargin = (90 * uu).toInt()
        lp.rightMargin = (32 * uu + if (voiceAvailable) 186 * uu else 0f).toInt()
        lp.height = (54 * uu).toInt()
        lp.width = LayoutParams.MATCH_PARENT
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, 22 * uu)
        val p = (14 * uu).toInt()
        input.setPadding(p, 0, p, 0)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean, maxW: Float, align: Paint.Align = Paint.Align.LEFT) {
        if (maxW <= 4f || s.isEmpty()) return
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
        tp.textSize = size; tp.color = color; tp.textAlign = align
        c.drawText(fit(s, maxW), x, y, tp)
    }

    private fun measure(s: String, size: Float, bold: Boolean): Float {
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context); tp.textSize = size
        return tp.measureText(s)
    }

    private fun fit(s: String, maxW: Float): String {
        if (tp.measureText(s) <= maxW) return s
        val n = tp.breakText(s, true, (maxW - tp.measureText("…")).coerceAtLeast(0f), null)
        return s.substring(0, n).trimEnd() + "…"
    }

    private fun wrap(s: String, maxW: Float, size: Float, bold: Boolean, maxLines: Int): List<String> {
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context); tp.textSize = size
        val out = ArrayList<String>()
        var cur = ""
        for (word in s.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val next = if (cur.isEmpty()) word else "$cur $word"
            if (tp.measureText(next) <= maxW) cur = next
            else {
                if (cur.isNotEmpty()) out.add(cur)
                cur = word
                if (out.size == maxLines) break
            }
        }
        if (cur.isNotEmpty() && out.size < maxLines) out.add(cur)
        if (out.size == maxLines && out.joinToString(" ").length < s.trim().length) out[maxLines - 1] = fit(out[maxLines - 1] + " …", maxW)
        return out
    }

    private fun box(c: Canvas, l: Float, t: Float, rr: Float, b: Float, color: Int) {
        fill.style = Paint.Style.FILL; fill.color = color
        r.set(l, t, rr, b); c.drawRect(r, fill)
    }

    private fun tag(c: Canvas, label: String, x: Float, y: Float, color: Int, alignRight: Boolean) {
        val lw = measure(label, 13 * u, true) + 12 * u
        val l = if (alignRight) x - lw else x
        box(c, l, y, l + lw, y + 22 * u, Color.argb(220, 0, 10, 40))
        text(c, label, l + 6 * u, y + 16 * u, 13 * u, color, true, lw)
    }

    private fun poster(c: Canvas, url: String, l: Float, t: Float, rr: Float, b: Float, dimmed: Boolean) {
        box(c, l, t, rr, b, Color.BLACK)
        val bmp: Bitmap = posters.get(url) ?: run {
            text(c, "ARCHIVE.ORG", (l + rr) / 2, (t + b) / 2 + 6 * u, 14 * u, faint, true, rr - l, Paint.Align.CENTER)
            return
        }
        // centre-crop to fill the frame
        val fw = rr - l; val fh = b - t
        val scale = max(fw / bmp.width, fh / bmp.height)
        val sw = (fw / scale).toInt().coerceAtMost(bmp.width); val sh = (fh / scale).toInt().coerceAtMost(bmp.height)
        val sx = (bmp.width - sw) / 2; val sy = (bmp.height - sh) / 2
        src.set(sx, sy, sx + sw, sy + sh)
        r.set(l, t, rr, b)
        bmpPaint.alpha = if (dimmed) 110 else 255
        c.drawBitmap(bmp, src, r, bmpPaint)
    }

    private fun mins(sec: Double) = if (sec > 0) "${((sec + 30) / 60).toInt()} MIN" else ""

    @android.annotation.SuppressLint("DrawAllocation") // a few rects/strings per frame; one redraw per keypress
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = uFor(width, height)
        val pad = 32 * u
        canvas.drawColor(deep)
        box(canvas, 0f, 0f, w, 70 * u, navy)
        box(canvas, 0f, 70 * u, w, 73 * u, yellow)
        text(canvas, "SLAMVISION", pad, 48 * u, 34 * u, yellow, true, w / 3)
        val lx = pad + measure("SLAMVISION", 34 * u, true) + 14 * u
        text(canvas, if (savedMode && !detailsOpen) "WATCH LATER" else "SEARCH ARCHIVE.ORG", lx, 47 * u, 22 * u, Color.WHITE, false, w / 3)
        text(canvas, "WATCH ONLY · NOTHING IS ADDED TO A CHANNEL", w - pad, 46 * u, 15 * u, dim, false, w / 2.6f, Paint.Align.RIGHT)
        cardHits.clear(); chipHits.clear(); actionHits.clear(); seasonHits.clear(); epHits.clear()
        if (detailsOpen) drawDetails(canvas, w, h, pad) else drawResults(canvas, w, h, pad)
        drawFooter(canvas, w, h, pad)
    }

    private fun drawResults(c: Canvas, w: Float, h: Float, pad: Float) {
        // search box frame + VOICE button
        val boxTop = 90 * u; val boxBottom = 144 * u
        val inputRight = w - pad - if (voiceAvailable) 186 * u else 0f
        if (focus == Focus.INPUT) {
            fill.style = Paint.Style.STROKE; fill.strokeWidth = 3 * u; fill.color = yellow
            r.set(pad - 2 * u, boxTop - 2 * u, inputRight + 2 * u, boxBottom + 2 * u); c.drawRect(r, fill)
            fill.style = Paint.Style.FILL
        }
        if (voiceAvailable) {
            voiceRect = RectF(w - pad - 172 * u, boxTop, w - pad, boxBottom)
            box(c, voiceRect.left, voiceRect.top, voiceRect.right, voiceRect.bottom, if (focus == Focus.VOICE) yellow else blue)
            text(c, "VOICE SEARCH", voiceRect.centerX(), voiceRect.centerY() + 7 * u, 18 * u, if (focus == Focus.VOICE) navy else Color.WHITE, true, voiceRect.width(), Paint.Align.CENTER)
        }

        // starter searches
        val chipTop = 156 * u; val chipH = 32 * u
        text(c, "TRY", pad, chipTop + 21 * u, 14 * u, faint, true, 60 * u)
        var cx = pad + 44 * u
        shortcuts.forEachIndexed { i, s ->
            val label = s.uppercase(Locale.US)
            val cw = measure(label, 15 * u, true) + 24 * u
            if (cx + cw > w - pad) return@forEachIndexed
            val on = focus == Focus.CHIPS && i == chipSel
            val current = !savedMode && query.equals(s, ignoreCase = true)
            box(c, cx, chipTop, cx + cw, chipTop + chipH, if (on) yellow else if (current) blue else panel)
            text(c, label, cx + cw / 2, chipTop + 22 * u, 15 * u, if (on) navy else Color.WHITE, true, cw, Paint.Align.CENTER)
            chipHits.add(RectF(cx, chipTop, cx + cw, chipTop + chipH) to i)
            cx += cw + 10 * u
        }

        val list = shown()
        val top = 220 * u
        val bottom = h - 80 * u
        val title = when {
            savedMode -> "YOUR WATCH LATER"
            query.isEmpty() -> "SEARCH ALL OF ARCHIVE.ORG"
            else -> "RESULTS FOR “${query.uppercase(Locale.US)}”"
        }
        val count = when {
            savedMode && list.isNotEmpty() -> "${list.size} SAVED ON THIS TV"
            !savedMode && list.isNotEmpty() -> "${list.size}${if (more) "+" else ""} FOUND"
            else -> ""
        }
        text(c, title, pad, top, 22 * u, Color.WHITE, true, w - 2 * pad - 220 * u)
        if (count.isNotEmpty()) text(c, count, w - pad, top, 17 * u, yellow, false, 220 * u, Paint.Align.RIGHT)
        val gridTop = top + 16 * u

        if (list.isEmpty()) {
            val lines = when {
                savedMode -> listOf("NOTHING SAVED YET", "OPEN ANY SEARCH RESULT AND PICK + WATCH LATER")
                loading -> listOf("SEARCHING ARCHIVE.ORG…")
                error != null -> listOf(error!!.uppercase(Locale.US), "PRESS OK ON THE SEARCH BOX, THEN SEARCH, TO TRY AGAIN")
                query.isNotEmpty() -> listOf("NOTHING FOUND", "TRY A WRESTLER, PROMOTION OR SHOW NAME")
                else -> listOf("PRESS OK TO TYPE  ·  THE KEYBOARD'S MIC WORKS TOO", "OR PICK ONE OF THE SEARCHES ABOVE")
            }
            lines.forEachIndexed { i, l -> text(c, l, pad, gridTop + 60 * u + i * 34 * u, 20 * u, if (i == 0) (if (error != null && !savedMode) red else yellow) else dim, i == 0, w - 2 * pad) }
            return
        }

        val gap = 14 * u
        val cardW = (w - 2 * pad - gap * (cols - 1)) / cols
        val posterH = cardW * 0.62f
        val cardH = posterH + 66 * u
        visRows = max(1, ((bottom - gridTop + gap) / (cardH + gap)).toInt())
        val selRow = sel / cols
        if (selRow < topRow) topRow = selRow
        if (selRow >= topRow + visRows) topRow = selRow - visRows + 1
        val gridFocused = focus == Focus.GRID
        for (vr in 0 until visRows) {
            for (cc in 0 until cols) {
                val i = (topRow + vr) * cols + cc
                val hit = list.getOrNull(i) ?: break
                val x0 = pad + cc * (cardW + gap)
                val y0 = gridTop + vr * (cardH + gap)
                val isSel = gridFocused && i == sel
                cardHits.add(RectF(x0, y0, x0 + cardW, y0 + cardH) to i)
                box(c, x0, y0, x0 + cardW, y0 + cardH, if (isSel) yellow else panel)
                val inset = 5 * u
                poster(c, hit.poster, x0 + inset, y0 + inset, x0 + cardW - inset, y0 + posterH, !hit.playable)
                if (hit.episodeCount > 1) tag(c, "${hit.episodeCount} EPS", x0 + inset, y0 + inset, yellow, false)
                if (hit.airsOn.isNotEmpty()) tag(c, "AIRS ON ${hit.airsOn}", x0 + cardW - inset, y0 + inset, cyan, true)
                if (!hit.playable) {
                    val by = y0 + posterH - 26 * u
                    box(c, x0 + inset, by, x0 + cardW - inset, y0 + posterH, Color.argb(210, 0, 0, 0))
                    text(c, "CAN'T PLAY HERE", x0 + cardW / 2, by + 18 * u, 13 * u, dim, true, cardW, Paint.Align.CENTER)
                } else if (!savedMode && isSaved(hit.id)) {
                    tag(c, "SAVED", x0 + cardW - inset, y0 + posterH - 26 * u, yellow, true)
                }
                val tColor = if (isSel) navy else Color.WHITE
                val lines = wrap(hit.title, cardW - 14 * u, 15 * u, true, 2)
                lines.forEachIndexed { li, l -> text(c, l, x0 + 7 * u, y0 + posterH + 19 * u + li * 19 * u, 15 * u, tColor, true, cardW - 14 * u) }
                val meta = listOf(hit.year?.toString() ?: "", mins(hit.durationSec)).filter { it.isNotBlank() }.joinToString("  ·  ")
                text(c, meta, x0 + 7 * u, y0 + cardH - 9 * u, 13 * u, if (isSel) navy else dim, false, cardW - 14 * u)
            }
        }
        val lastShownRow = topRow + visRows - 1
        if (topRow > 0) text(c, "▲", w - pad / 2, gridTop + 10 * u, 12 * u, yellow, true, 30 * u, Paint.Align.CENTER)
        if ((lastShownRow + 1) * cols < list.size || (!savedMode && more)) text(c, "▼", w - pad / 2, bottom, 12 * u, yellow, true, 30 * u, Paint.Align.CENTER)
        if (savedMode) return
        if (loading) text(c, "LOADING MORE…", pad, bottom + 2 * u, 14 * u, dim, true, w / 3)
        else if (error != null) text(c, error!!.uppercase(Locale.US) + "  ·  OK TO TRY AGAIN", pad, bottom + 2 * u, 14 * u, red, true, w - 2 * pad)
        // next page as you get near the end
        if (more && !loading && error == null && sel / cols >= (hits.size - 1) / cols - 1) loadPage(page + 1)
    }

    private fun drawDetails(c: Canvas, w: Float, h: Float, pad: Float) {
        val hit = item?.hit ?: detailHit ?: return
        val pTop = 92 * u
        val pW = 280 * u; val pH = 210 * u
        poster(c, hit.poster, pad, pTop, pad + pW, pTop + pH, !hit.playable)
        val tx = pad + pW + 28 * u
        val tw = w - pad - tx
        val titleLines = wrap(hit.title, tw, 30 * u, true, 2)
        titleLines.forEachIndexed { i, l -> text(c, l, tx, pTop + 30 * u + i * 36 * u, 30 * u, Color.WHITE, true, tw) }
        var y = pTop + 30 * u + titleLines.size * 36 * u
        val it2 = item
        val eps = if (it2 != null && it2.episodes.size > 1) "${it2.episodes.size} EPISODES" else ""
        val meta = listOf(hit.year?.toString() ?: "", mins(hit.durationSec), eps, if (hit.airsOn.isNotEmpty()) "AIRS ON ${hit.airsOn}" else "")
            .filter { it.isNotBlank() }.joinToString("  ·  ")
        text(c, meta, tx, y, 18 * u, yellow, true, tw)
        y += 32 * u
        val about = when {
            it2 == null && itemError != null -> itemError!!
            it2 == null -> "READING ARCHIVE.ORG…"
            else -> hit.synopsis.ifBlank { "No description on Archive.org." }
        }
        wrap(about, tw, 17 * u, false, 4).forEachIndexed { i, l -> text(c, l, tx, y + i * 24 * u, 17 * u, if (it2 == null && itemError != null) red else dim, false, tw) }

        val actTop = pTop + pH + 22 * u
        val bottom = h - 84 * u
        if (it2 == null) return
        if (!hit.playable) {
            text(c, "CAN'T PLAY HERE", pad, actTop + 30 * u, 26 * u, dim, true, w - 2 * pad)
            text(c, "Archive.org has no copy of this one that plays on a TV.", pad, actTop + 62 * u, 17 * u, faint, false, w - 2 * pad)
            return
        }
        // ▶ PLAY  + WATCH LATER
        val saved = isSaved(hit.id)
        val labels = listOf(if (seasons.isEmpty()) "▶  PLAY" else "▶  PLAY ${seasons[seasonSel.coerceIn(0, seasons.lastIndex)].label.let { if (it == "EPISODES") "EPISODE 1" else "$it, EP 1" }}",
            if (saved) "✓  SAVED · OK REMOVES" else "+  WATCH LATER")
        var bx = pad
        labels.forEachIndexed { i, l ->
            val bw = measure(l, 18 * u, true) + 40 * u
            val on = focus == Focus.ACTIONS && actionSel == i
            box(c, bx, actTop, bx + bw, actTop + 46 * u, if (on) yellow else if (i == 1 && saved) blue else panel)
            text(c, l, bx + bw / 2, actTop + 30 * u, 18 * u, if (on) navy else Color.WHITE, true, bw, Paint.Align.CENTER)
            actionHits.add(RectF(bx, actTop, bx + bw, actTop + 46 * u) to i)
            bx += bw + 14 * u
        }
        val rows = episodeRows()
        if (rows.isEmpty()) return
        val listTop = actTop + 62 * u
        val rowH = 42 * u
        val visible = max(1, ((bottom - listTop) / rowH).toInt())
        var ex = pad
        if (seasons.size > 1) {
            val sx1 = pad + pW
            var sTop = (seasonSel - visible + 1).coerceAtLeast(0)
            if (seasonSel < sTop) sTop = seasonSel
            for (vi in 0 until visible) {
                val i = sTop + vi
                val s = seasons.getOrNull(i) ?: break
                val yy = listTop + vi * rowH
                seasonHits.add(RectF(pad, yy, sx1, yy + rowH - 4 * u) to i)
                val isSel = i == seasonSel
                if (isSel) box(c, pad, yy, sx1, yy + rowH - 4 * u, if (focus == Focus.SEASONS) yellow else blue)
                text(c, "${s.label}  (${s.episodes.size})", pad + 14 * u, yy + rowH * 0.62f, 18 * u,
                    if (isSel && focus == Focus.SEASONS) navy else Color.WHITE, isSel, sx1 - pad - 20 * u)
            }
            ex = tx
        }
        if (epSel < epTop) epTop = epSel
        if (epSel >= epTop + visible) epTop = epSel - visible + 1
        val ex1 = w - pad
        for (vi in 0 until visible) {
            val i = epTop + vi
            if (i > rows.lastIndex) break
            val ep = rows[i]
            val yy = listTop + vi * rowH
            epHits.add(RectF(ex, yy, ex1, yy + rowH - 4 * u) to i)
            val isSel = i == epSel && focus == Focus.EPISODES
            if (isSel) box(c, ex, yy, ex1, yy + rowH - 4 * u, yellow)
            val num = ep.episode?.let { "E$it" } ?: "${i + 1}"
            val m = mins(ep.durationSec)
            val mw = if (m.isEmpty()) 0f else 90 * u
            text(c, num, ex + 14 * u, yy + rowH * 0.62f, 16 * u, if (isSel) navy else yellow, true, 60 * u)
            text(c, ep.title, ex + 74 * u, yy + rowH * 0.62f, 17 * u, if (isSel) navy else Color.WHITE, isSel, ex1 - ex - 90 * u - mw)
            if (m.isNotEmpty()) text(c, m, ex1 - 14 * u, yy + rowH * 0.62f, 14 * u, if (isSel) navy else dim, false, mw, Paint.Align.RIGHT)
        }
        if (epTop + visible < rows.size) text(c, "▼", ex1 - 8 * u, bottom + 12 * u, 12 * u, yellow, true, 30 * u, Paint.Align.CENTER)
    }

    private fun drawFooter(c: Canvas, w: Float, h: Float, pad: Float) {
        val y0 = h - 64 * u
        box(c, 0f, y0, w, h, navy)
        box(c, 0f, y0, w, y0 + 2 * u, blue)
        val playable = item?.hit?.playable == true
        val hint = when {
            detailsOpen && playable && focus == Focus.ACTIONS -> "◀ ▶ CHOOSE  ·  OK  ·  ${if (episodeRows().isNotEmpty()) "▼ EPISODES  ·  " else ""}BACK ${if (savedMode) "WATCH LATER" else "RESULTS"}"
            detailsOpen && playable && seasons.size > 1 -> "▲▼ CHOOSE  ·  ◀ ▶ SEASONS / EPISODES  ·  OK PLAY  ·  BACK RESULTS"
            detailsOpen && playable -> "▲▼ CHOOSE  ·  OK PLAY  ·  BACK RESULTS"
            detailsOpen -> "BACK RESULTS"
            focus == Focus.INPUT -> "OK TYPE (OR TAP THE MIC)  ·  ▼ STARTER SEARCHES  ·  BACK ON DEMAND"
            focus == Focus.VOICE -> "OK SAY IT  ·  ◀ TYPE  ·  BACK ON DEMAND"
            focus == Focus.CHIPS -> "◀ ▶ CHOOSE  ·  OK SEARCH IT  ·  ▲ TYPE  ·  ▼ RESULTS  ·  BACK ON DEMAND"
            else -> "OK OPEN  ·  ▲ STARTER SEARCHES  ·  CH+/− PAGE  ·  BACK ON DEMAND"
        }
        text(c, hint, w - pad, y0 + 40 * u, 16 * u, cyan, false, w - 2 * pad, Paint.Align.RIGHT)
    }
}
