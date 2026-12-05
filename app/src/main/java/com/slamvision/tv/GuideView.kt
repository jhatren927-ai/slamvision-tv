package com.slamvision.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Prevue-style grid guide drawn directly on a Canvas (fast on low-end Fire TV sticks).
 * D-pad: Up/Down channels (wraps), Left/Right programs, CH+/CH- page, OK tunes, Back closes.
 * The top row is ON DEMAND (OK or Menu opens the tape library).
 * Touch: tap a program to tune, drag to scroll, tap the top area to close.
 */
class GuideView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    interface Listener {
        fun onTune(channelId: String)
        fun onClose()
        fun onOnDemand()
        fun onSupport()
        fun onReportWrongChannel()
    }

    var listener: Listener? = null

    private var guide: Guide? = null
    private var tunedChannelId: String? = null
    private var message: String? = null

    private var selRow = 0
    private var selSlot = -1
    private var topRow = 0
    private var viewStart = 0L
    private var focusTime = 0L
    private var followSelection = true

    private val timeFmt: DateFormat = android.text.format.DateFormat.getTimeFormat(context)
    private val dayFmt = SimpleDateFormat("EEE M/d", Locale.US)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    private val navy = Color.rgb(0, 17, 68)
    private val blue = Color.rgb(0, 34, 136)
    private val blueNow = Color.rgb(16, 52, 168)
    private val yellow = Color.rgb(250, 204, 21)
    private val green = Color.rgb(110, 231, 160)
    private val dim = Color.rgb(159, 179, 217)
    private val cyan = Color.rgb(143, 211, 255)

    // layout (computed in onDraw from height so it scales on any screen)
    private var u = 1f
    private var gridTop = 0f
    private var rowsTop = 0f
    private var rowH = 0f
    private var chanX0 = 0f
    private var gridX0 = 0f
    private var gridX1 = 0f
    private var visibleRows = 1
    private var odTop = 0f
    private var odBottom = 0f
    private var nielsenTop = 0f
    private var nielsenBottom = 0f
    private var ratings: List<RatingRow> = emptyList()
    private var nielsenFocus = 0
    private var supportFocus = false
    private var supportLeft = 0f
    private var reportChipFocus = false
    private var reportChipLeft = 0f
    private var reportChipTop = 0f
    private var reportChipRight = 0f
    private var reportChipBottom = 0f

    private val spanMs: Long
        get() = if (width > 0 && height > 0 && width.toFloat() / height < 1.4f) 60 * 60_000L else 120 * 60_000L

    private val tick = Runnable {
        if (visibility == VISIBLE && isAttachedToWindow) {
            invalidate()
            scheduleTick()
        }
    }

    /** Redraw every 15 s while visible so the clock, "ON NOW" and the ruler now-marker stay current. */
    private fun scheduleTick() {
        removeCallbacks(tick)
        if (visibility == VISIBLE && isAttachedToWindow) postDelayed(tick, 15_000)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, vis: Int) {
        super.onVisibilityChanged(changedView, vis)
        if (vis == VISIBLE) scheduleTick() else removeCallbacks(tick)
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun showMessage(msg: String) {
        message = msg
        invalidate()
    }

    /**
     * @param keepPlace if the guide is already open, keep the user's channel, time window and
     * highlight so a background refresh doesn't yank the cursor back to now.
     */
    fun setRatings(rows: List<RatingRow>) {
        ratings = rows
        if (nielsenFocus !in ratings.indices) nielsenFocus = 0
        invalidate()
    }

    fun ratings(): List<RatingRow> = ratings
    fun nielsenIndex(): Int = nielsenFocus
    fun focusNielsen(index: Int = nielsenFocus) {
        if (ratings.isEmpty()) return
        selRow = -2
        nielsenFocus = index.coerceIn(0, ratings.lastIndex)
        supportFocus = false
        reportChipFocus = false
        followSelection = true
        invalidate()
    }

    /** Land on the On Demand chip (not Support). Used by navigation and tests. */
    fun focusOnDemand() {
        selRow = -1
        supportFocus = false
        reportChipFocus = false
        followSelection = true
        invalidate()
    }

    fun onDemandFocused(): Boolean = selRow == -1 && !supportFocus
    fun supportFocused(): Boolean = selRow == -1 && supportFocus
    fun reportChipFocused(): Boolean = reportChipFocus

    fun focusReportChip(): Boolean {
        if (selectedProgram() == null) return false
        reportChipFocus = true
        invalidate()
        return true
    }

    fun setGuide(g: Guide, tunedId: String?, keepPlace: Boolean = false) {
        val prevId = if (keepPlace && selRow >= 0) rows().getOrNull(selRow)?.channel?.id else null
        val prevView = viewStart
        val prevFocus = focusTime
        val prevTop = topRow
        val prevSelRow = selRow
        val prevFollow = followSelection
        guide = g
        tunedChannelId = tunedId
        message = if (g.rows.isEmpty()) "GUIDE IS EMPTY RIGHT NOW" else null
        val now = ServerClock.now()
        if (keepPlace && (prevSelRow < 0 || prevId != null)) {
            selRow = if (prevSelRow < 0) prevSelRow else g.rows.indexOfFirst { it.channel.id == prevId }.let { if (it >= 0) it else 0 }
            viewStart = max(prevView, minViewStart())
            focusTime = prevFocus
            selSlot = slotAt(selRow, focusTime)
            topRow = prevTop
            followSelection = prevFollow
        } else {
            viewStart = TimeUtil.floorHalfHour(now)
            focusTime = now
            selRow = g.rows.indexOfFirst { it.channel.id == tunedId }.coerceAtLeast(0)
            selSlot = slotAt(selRow, focusTime)
            topRow = max(0, selRow - 2)
            followSelection = true
        }
        invalidate()
    }

    fun hasGuide() = guide != null

    // ---------- navigation ----------

    private fun rows() = guide?.rows ?: emptyList()

    private fun minViewStart() = TimeUtil.floorHalfHour(ServerClock.now())

    /**
     * Latest time every channel has listings for. Past this the feed has nothing, so the grid must
     * never scroll there (that is what showed up as rows of empty "gaps").
     */
    private fun dataEndMs(): Long {
        val g = guide ?: return 0L
        val ends = g.rows.mapNotNull { r -> r.slots.lastOrNull()?.endMs }
        val covered = ends.minOrNull() ?: g.windowEndMs
        return max(g.windowEndMs, covered)
    }

    /** Furthest the 30-minute grid can scroll right and still be full of listings. */
    private fun maxViewStart(): Long {
        val end = dataEndMs()
        // Floor so the right edge stays inside the listings.
        val last = TimeUtil.floorHalfHour(end - spanMs)
        return max(minViewStart(), last)
    }

    private fun slotAt(row: Int, t: Long): Int {
        val slots = rows().getOrNull(row)?.slots ?: return -1
        if (slots.isEmpty()) return -1
        slots.indexOfFirst { it.contains(t) }.let { if (it >= 0) return it }
        slots.indexOfFirst { it.endMs > t }.let { if (it >= 0) return it }
        return slots.lastIndex
    }

    private fun selectedSlot(): Slot? = rows().getOrNull(selRow)?.slots?.getOrNull(selSlot)

    fun selectedChannel(): Channel? = rows().getOrNull(selRow)?.channel
    fun selectedProgram(): Program? = selectedSlot()?.program
    fun onProgramRow(): Boolean = selRow >= 0

    private fun nowOnChannel(channelId: String, now: Long): Slot? {
        val row = rows().firstOrNull { it.channel.id == channelId } ?: return null
        return row.slots.firstOrNull { it.contains(now) }
    }

    private fun keepSlotInView() {
        val s = selectedSlot() ?: return
        val viewEnd = viewStart + spanMs
        if (s.startMs >= viewEnd) viewStart = min(TimeUtil.floorHalfHour(s.startMs), maxViewStart())
        else if (s.endMs <= viewStart) viewStart = max(TimeUtil.floorHalfHour(s.startMs), minViewStart())
        focusTime = max(s.startMs, viewStart)
    }

    /** Row -2 is Nielsen, -1 is On Demand; Up/Down wrap through both. */
    private fun moveRow(delta: Int) {
        val n = rows().size
        if (n == 0) return
        val extra = 2 // Nielsen + On Demand
        selRow = (selRow + extra + delta).mod(n + extra) - extra
        supportFocus = false
        reportChipFocus = false
        if (selRow >= 0) selSlot = slotAt(selRow, focusTime)
        followSelection = true
        invalidate()
    }

    private fun moveSlot(delta: Int) {
        if (selRow == -2 && ratings.isNotEmpty()) {
            nielsenFocus = (nielsenFocus + delta).coerceIn(0, ratings.lastIndex)
            invalidate()
            return
        }
        if (selRow == -1) {
            supportFocus = delta > 0
            invalidate()
            return
        }
        val slots = rows().getOrNull(selRow)?.slots ?: return
        val next = selSlot + delta
        if (next !in slots.indices) return
        if (delta < 0 && slots[next].endMs <= minViewStart()) return // don't browse into the past
        if (delta > 0 && slots[next].startMs >= maxViewStart() + spanMs) return // nothing listed past here
        selSlot = next
        keepSlotInView()
        followSelection = true
        invalidate()
    }

    private fun tuneSelected() {
        if (selRow == -2) {
            ratings.getOrNull(nielsenFocus)?.let { listener?.onTune(it.channelId) }
            return
        }
        if (selRow == -1) {
            if (supportFocus) listener?.onSupport() else listener?.onOnDemand()
            return
        }
        val row = rows().getOrNull(selRow) ?: return
        listener?.onTune(row.channel.id)
    }

    fun handleKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_INFO -> {
                if (selectedProgram() != null) { reportChipFocus = true; invalidate() } else return false
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                if (reportChipFocus) { reportChipFocus = false; invalidate(); return true }
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> moveRow(-1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> moveRow(1)
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> moveSlot(-1)
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> moveSlot(1)
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> moveRow(-max(1, visibleRows))
                    else -> moveRow(max(1, visibleRows))
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> {
                if (reportChipFocus) listener?.onReportWrongChannel() else tuneSelected()
            }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_BUTTON_Y -> listener?.onOnDemand()
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> {
                if (reportChipFocus) { reportChipFocus = false; invalidate() } else listener?.onClose()
            }
            KeyEvent.KEYCODE_GUIDE -> listener?.onClose()
            else -> return false
        }
        return true
    }

    // ---------- touch ----------

    private var accX = 0f
    private var accY = 0f
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean { accX = 0f; accY = 0f; return true }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (e.y in reportChipTop..reportChipBottom && e.x in reportChipLeft..reportChipRight && selectedProgram() != null) {
                listener?.onReportWrongChannel(); return true
            }
            if (e.y < gridTop) { listener?.onClose(); return true }
            if (e.y in odTop..odBottom) {
                if (supportLeft > 0f && e.x >= supportLeft) listener?.onSupport() else listener?.onOnDemand()
                return true
            }
            if (e.y in nielsenTop..nielsenBottom && ratings.isNotEmpty()) {
                // Tap a fifth of the bar to pick that ranked channel.
                val i = ((e.x - chanX0) / (gridX1 - chanX0) * ratings.size).toInt().coerceIn(0, ratings.lastIndex)
                listener?.onTune(ratings[i].channelId)
                return true
            }
            if (e.y < rowsTop || rowH <= 0f) return true
            val row = topRow + floor((e.y - rowsTop) / rowH).toInt()
            val list = rows()
            if (row !in list.indices) return true
            selRow = row
            selSlot = if (e.x >= gridX0) {
                val t = viewStart + ((e.x - gridX0) / (gridX1 - gridX0) * spanMs).toLong()
                slotAt(row, t)
            } else slotAt(row, focusTime)
            invalidate()
            tuneSelected()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            followSelection = false
            accY += dy; accX += dx
            val n = rows().size
            while (rowH > 0 && abs(accY) >= rowH) {
                val step = if (accY > 0) 1 else -1
                topRow = (topRow + step).coerceIn(0, max(0, n - visibleRows))
                accY -= step * rowH
            }
            val colW = (gridX1 - gridX0) / (spanMs / (30 * 60_000L))
            while (colW > 0 && abs(accX) >= colW) {
                val step = if (accX > 0) 1 else -1
                viewStart = (viewStart + step * 30 * 60_000L).coerceIn(minViewStart(), maxViewStart())
                accX -= step * colW
            }
            invalidate()
            return true
        }
    })

    private var headerShader: Shader? = null

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Stay dark all the way across so right-side hints and the clock stay readable
        // over live video (and in screenshots composited on a light background).
        headerShader = LinearGradient(0f, 0f, w.toFloat(), 0f,
            intArrayOf(Color.argb(252, 0, 8, 40), Color.argb(248, 0, 14, 56), Color.argb(230, 0, 12, 48)),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val handled = gestures.onTouchEvent(event)
        if (event.action == MotionEvent.ACTION_UP) performClick()
        return handled || super.onTouchEvent(event)
    }

    override fun performClick(): Boolean = super.performClick()

    // ---------- drawing ----------

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean, maxW: Float, align: Paint.Align = Paint.Align.LEFT, halo: Boolean = false) {
        if (maxW <= 4f) return
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
        tp.textSize = size
        tp.color = color
        tp.textAlign = align
        if (halo) tp.setShadowLayer((6 * u).coerceAtLeast(6f), 0f, 0f, Color.argb(255, 0, 6, 24))
        // Ellipsize with measureText so the last letter (and the "…") is never clipped off.
        val budget = (maxW - 4f).coerceAtLeast(1f)
        var t = s
        if (tp.measureText(t) > budget) {
            val e = "…"
            if (tp.measureText(e) >= budget) {
                t = e
            } else {
                var lo = 0
                var hi = s.length
                while (lo < hi) {
                    val mid = (lo + hi + 1) ushr 1
                    if (tp.measureText(s.take(mid) + e) <= budget) lo = mid else hi = mid - 1
                }
                t = if (lo == 0) e else s.take(lo).trimEnd() + e
            }
        }
        // Clip so a wide glyph can never paint into the next cell or off the right edge.
        val top = y - size * 1.35f
        val bot = y + size * 0.55f
        val (left, right) = when (align) {
            Paint.Align.RIGHT -> x - maxW to x
            Paint.Align.CENTER -> x - maxW / 2 to x + maxW / 2
            else -> x to x + maxW
        }
        c.save()
        c.clipRect(left, top, right, bot)
        c.drawText(t, x, y, tp)
        c.restore()
        if (halo) tp.clearShadowLayer()
    }

    /** Hint label with a dark pill so it stays readable on the header's right edge. */
    private fun hintText(c: Canvas, s: String, x: Float, y: Float, size: Float, maxW: Float, align: Paint.Align = Paint.Align.LEFT) {
        tp.typeface = Fonts.regular(context)
        tp.textSize = size
        val budget = (maxW - 4f).coerceAtLeast(1f)
        var t = s
        if (tp.measureText(t) > budget) {
            val e = "…"
            var lo = 0
            var hi = s.length
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (tp.measureText(s.take(mid) + e) <= budget) lo = mid else hi = mid - 1
            }
            t = if (lo == 0) e else s.take(lo).trimEnd() + e
        }
        val tw = tp.measureText(t)
        val left = when (align) {
            Paint.Align.RIGHT -> x - tw
            Paint.Align.CENTER -> x - tw / 2
            else -> x
        }
        r.set(left - 10 * u, y - size * 1.05f, left + tw + 10 * u, y + size * 0.4f)
        fill.color = Color.argb(235, 0, 8, 32)
        c.drawRoundRect(r, 4 * u, 4 * u, fill)
        text(c, s, x, y, size, cyan, false, maxW, align, halo = true)
    }

    private fun fmt(t: Long): String {
        val tz = TimeZone.getDefault()
        timeFmt.timeZone = tz
        dayFmt.timeZone = tz
        return timeFmt.format(Date(t))
    }


    /** Test hooks: per draw, listing gaps painted, whole tapes drawn with no title, and titled cells. */
    internal var debugGapCells = 0
        private set
    internal var debugUntitledCells = 0
        private set
    internal var debugTitledCells = 0
        private set
    internal fun debugViewStart() = viewStart
    internal fun debugMaxViewStart() = maxViewStart()

    private fun xOf(t: Long) = gridX0 + (t - viewStart).toFloat() / spanMs * (gridX1 - gridX0)

    @android.annotation.SuppressLint("DrawAllocation") // small strings/Date for labels; ~1 redraw per keypress
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = min(h / 720f, w / 1000f)
        // ~5% of a 1080p screen, so titles stay inside the TV overscan box.
        val pad = 40 * u
        val now = ServerClock.now()
        if (viewStart < minViewStart()) viewStart = minViewStart()
        debugGapCells = 0; debugUntitledCells = 0; debugTitledCells = 0
        if (guide != null && viewStart > maxViewStart()) viewStart = maxViewStart()

        // ----- header: translucent panel on the left, live video shows through on the right
        // Nielsen focus uses a taller header so the Top 5 can sit at 10-foot type sizes.
        gridTop = if (selRow == -2 && ratings.isNotEmpty()) 292 * u else 240 * u
        val panelW = w * 0.64f
        fill.shader = headerShader
        canvas.drawRect(0f, 0f, w, gridTop, fill)
        fill.shader = null

        text(canvas, "SLAMVISION", pad, 70 * u, 44 * u, yellow, true, panelW - 2 * pad)
        tp.typeface = Fonts.bold(context); tp.textSize = 44 * u
        val logoW = tp.measureText("SLAMVISION")
        text(canvas, "CHANNEL GUIDE", pad + logoW + 18 * u, 68 * u, 18 * u, dim, false, panelW - logoW - 200 * u)
        text(canvas, fmt(now), panelW - pad, 70 * u, 28 * u, Color.WHITE, true, 220 * u, Paint.Align.RIGHT)

        val rowsList = rows()
        val selChannel = rowsList.getOrNull(selRow)?.channel
        val sel = selectedSlot()
        val detailW = panelW - 2 * pad
        if (selRow == -2) {
            text(canvas, "NIELSEN RATINGS  ·  THIS WEEK", pad, 108 * u, 28 * u, Color.WHITE, true, (w - 2 * pad) * 0.58f)
            if (ratings.isEmpty()) {
                text(canvas, "The ratings are still being tallied. Keep watching.", pad, 160 * u, 20 * u, dim, false, w - 2 * pad)
            } else {
                val top5 = ratings.take(5)
                val maxShare = top5.maxOf { it.share }.coerceAtLeast(1)
                val gapC = 10 * u
                val cardsLeft = pad
                val cardsRight = w - pad
                val cardW = (cardsRight - cardsLeft - gapC * (top5.size - 1)) / top5.size
                val cardTop = 122 * u
                val cardBot = 274 * u
                top5.forEachIndexed { i, row ->
                    val left = cardsLeft + i * (cardW + gapC)
                    r.set(left, cardTop, left + cardW, cardBot)
                    val picked = i == nielsenFocus
                    fill.color = if (picked) Color.rgb(28, 70, 200) else Color.rgb(0, 28, 110)
                    canvas.drawRoundRect(r, 6 * u, 6 * u, fill)
                    if (picked) {
                        stroke.color = yellow
                        stroke.strokeWidth = 3 * u
                        canvas.drawRoundRect(r, 6 * u, 6 * u, stroke)
                    }
                    val inner = 14 * u
                    val nameColor = if (picked) yellow else Color.WHITE
                    text(canvas, row.rank.toString(), left + inner, cardTop + 46 * u, 42 * u, nameColor, true, cardW * 0.42f)
                    text(canvas, "${row.share}%", left + cardW - inner, cardTop + 42 * u, 24 * u, if (picked) yellow else green, true, cardW * 0.45f, Paint.Align.RIGHT)
                    text(canvas, "CH ${row.number.toString().padStart(2, '0')}", left + inner, cardTop + 70 * u, 16 * u, dim, false, cardW - inner * 2)
                    text(canvas, row.displayName().uppercase(Locale.US), left + inner, cardTop + 96 * u, 20 * u, nameColor, true, cardW - inner * 2)
                    val barLeft = left + inner
                    val barRight = left + cardW - inner
                    val barTop = cardTop + 110 * u
                    val barH = 7 * u
                    val track = RectF(barLeft, barTop, barRight, barTop + barH)
                    fill.color = Color.rgb(0, 16, 56)
                    canvas.drawRoundRect(track, 3 * u, 3 * u, fill)
                    val frac = (row.share.toFloat() / maxShare).coerceIn(0.08f, 1f)
                    track.right = barLeft + (barRight - barLeft) * frac
                    fill.color = yellow
                    canvas.drawRoundRect(track, 3 * u, 3 * u, fill)
                    val on = nowOnChannel(row.channelId, now)
                    val sub = if (on != null) "ON NOW  ${on.program.title}" else "—"
                    text(canvas, sub, left + inner, cardTop + 138 * u, 16 * u, if (on != null) green else dim, false, cardW - inner * 2)
                }
            }
        } else if (selRow == -1) {
            if (supportFocus) {
                text(canvas, "SUPPORT SLAMVISION", pad, 126 * u, 34 * u, Color.WHITE, true, detailW)
                text(canvas, "LOVE THE CHANNEL? SCAN TO CHIP IN ON KO-FI. KEEPS THE TAPES ROLLING.", pad, 162 * u, 20 * u, yellow, false, detailW)
                text(canvas, Support.SHORT, pad, 194 * u, 18 * u, dim, false, detailW)
            } else {
                text(canvas, "ON DEMAND", pad, 126 * u, 34 * u, Color.WHITE, true, detailW)
                text(canvas, "EVERY TAPE ON EVERY CHANNEL · WATCH FROM THE START, PICK UP WHERE YOU LEFT OFF", pad, 162 * u, 20 * u, yellow, false, detailW)
                text(canvas, "Browse shelves by channel, with Continue watching and Just added at the top.", pad, 194 * u, 18 * u, dim, false, detailW)
            }
        } else if (sel != null && selChannel != null) {
            val titleW = detailW - 200 * u
            text(canvas, sel.program.title, pad, 126 * u, 34 * u, Color.WHITE, true, titleW)
            val onNow = sel.contains(now)
            val line2 = buildString {
                append("CH ").append(selChannel.number).append(" · ").append(selChannel.callsign)
                append(" · ").append(fmt(sel.startMs)).append(" – ").append(fmt(sel.endMs))
                if (onNow) append(" · ON NOW · ").append(TimeUtil.remaining(sel.endMs - now))
            }
            text(canvas, line2, pad, 162 * u, 20 * u, yellow, false, detailW)
            val line3 = listOfNotNull(sel.program.episode, sel.block?.uppercase(Locale.US), sel.program.year, selChannel.displayName())
                .filter { it.isNotBlank() }.joinToString("  ·  ")
            text(canvas, line3, pad, 194 * u, 18 * u, dim, false, detailW)
        } else if (selChannel != null) {
            text(canvas, selChannel.displayName(), pad, 126 * u, 34 * u, Color.WHITE, true, detailW)
            text(canvas, selChannel.tagline, pad, 162 * u, 20 * u, yellow, false, detailW)
        }
        // Wrong channel? chip in the program detail — only focused deliberately (INFO, then OK).
        reportChipLeft = 0f; reportChipTop = 0f; reportChipRight = 0f; reportChipBottom = 0f
        if (selRow >= 0 && sel != null) {
            val label = "WRONG CHANNEL?"
            tp.typeface = Fonts.bold(context)
            tp.textSize = 16 * u
            val tw = tp.measureText(label)
            val chipH = 28 * u
            val chipW = tw + 28 * u
            val cx1 = panelW - pad
            val cx0 = cx1 - chipW
            val cy0 = 126 * u
            val cy1 = cy0 + chipH
            reportChipLeft = cx0; reportChipTop = cy0; reportChipRight = cx1; reportChipBottom = cy1
            r.set(cx0, cy0, cx1, cy1)
            fill.color = if (reportChipFocus) yellow else Color.rgb(0, 20, 72)
            canvas.drawRoundRect(r, 4 * u, 4 * u, fill)
            if (!reportChipFocus) {
                stroke.color = yellow
                stroke.strokeWidth = 2 * u
                canvas.drawRoundRect(r, 4 * u, 4 * u, stroke)
            }
            text(canvas, label, r.centerX(), r.bottom - 8 * u, 16 * u, if (reportChipFocus) navy else yellow, true, chipW - 8 * u, Paint.Align.CENTER)
        }

        val hint = when {
            selRow == -2 -> "OK  TUNE IN     ◀ ▶  PICK     ▲ ▼  MOVE     BACK  CLOSE"
            selRow == -1 && supportFocus -> "OK  OPEN SUPPORT     ◀  ON DEMAND     ▲ ▼  MOVE     BACK  CLOSE"
            selRow == -1 -> "OK  OPEN ON DEMAND     ▶  SUPPORT     ▲ ▼  CHANNELS     BACK  CLOSE"
            else -> "OK  TUNE IN     INFO  WRONG CHANNEL?     ▲ ▼ ◀ ▶  MOVE     MENU  ON DEMAND     BACK  CLOSE"
        }
        if (selRow == -2 && ratings.isNotEmpty()) {
            // Sit the hint on the title row so it doesn't crowd the Top 5 cards.
            hintText(canvas, hint, w - pad, 108 * u, 16 * u, (w - 2 * pad) * 0.40f, Paint.Align.RIGHT)
        } else {
            hintText(canvas, hint, pad, 230 * u, 16 * u, w - 2 * pad)
        }

        // ----- grid
        fill.color = navy
        canvas.drawRect(0f, gridTop, w, h, fill)
        chanX0 = pad
        val numDigits = max(2, rowsList.maxOfOrNull { it.channel.number.toString().length } ?: 2)
        tp.typeface = Fonts.bold(context)
        tp.textSize = if (numDigits >= 3) 26 * u else 30 * u
        val numColW = tp.measureText("0".repeat(numDigits)) + 18 * u
        val chanW = max(248 * u, numColW + 148 * u)
        gridX0 = chanX0 + chanW
        gridX1 = w - pad
        val gap = 3 * u
        val rad = 5 * u
        val emptyBlue = Color.rgb(0, 20, 78)
        val cellBlue = blue
        val nowBlue = blueNow

        // ON DEMAND bar (row -1) with a SUPPORT chip on the right
        odTop = gridTop + 8 * u
        odBottom = odTop + 38 * u
        val supportW = 240 * u
        supportLeft = gridX1 - supportW
        val odSel = selRow == -1 && !supportFocus
        val supSel = selRow == -1 && supportFocus
        r.set(chanX0, odTop, supportLeft - 6 * u, odBottom)
        fill.color = if (odSel) yellow else blue
        canvas.drawRoundRect(r, rad, rad, fill)
        text(canvas, "★  ON DEMAND  ·  EVERY TAPE, ANY TIME  ·  PRESS OK", r.left + 14 * u, r.bottom - 11 * u, 20 * u,
            if (odSel) navy else yellow, true, r.width() - 28 * u)
        r.set(supportLeft, odTop, gridX1, odBottom)
        fill.color = if (supSel) yellow else blue
        canvas.drawRoundRect(r, rad, rad, fill)
        text(canvas, "★  SUPPORT", r.centerX(), r.bottom - 11 * u, 20 * u,
            if (supSel) navy else yellow, true, r.width() - 20 * u, Paint.Align.CENTER)

        // Nielsen Ratings bar (row -2)
        nielsenTop = odBottom + 6 * u
        nielsenBottom = nielsenTop + 36 * u
        r.set(chanX0, nielsenTop, gridX1, nielsenBottom)
        val nielsenSel = selRow == -2
        fill.color = if (nielsenSel) yellow else blue
        canvas.drawRoundRect(r, rad, rad, fill)
        val top5Bar = ratings.take(5)
        if (top5Bar.isEmpty()) {
            text(canvas, "★  NIELSEN RATINGS  ·  THIS WEEK  ·  STILL BEING TALLIED",
                r.left + 14 * u, r.bottom - 10 * u, 16 * u,
                if (nielsenSel) navy else yellow, true, r.width() - 28 * u)
        } else {
            val cellW = r.width() / top5Bar.size
            top5Bar.forEachIndexed { i, row ->
                val left = r.left + i * cellW
                val cell = RectF(left + 2 * u, r.top + 3 * u, left + cellW - 2 * u, r.bottom - 3 * u)
                val picked = nielsenSel && i == nielsenFocus
                if (picked) {
                    fill.color = navy
                    canvas.drawRoundRect(cell, 4 * u, 4 * u, fill)
                }
                val label = "#${row.rank}   ${row.number.toString().padStart(2, '0')}   ${row.share}%"
                text(
                    canvas, label, cell.centerX(), r.bottom - 11 * u, 16 * u,
                    when {
                        picked -> yellow
                        nielsenSel -> navy
                        else -> yellow
                    },
                    true, cell.width() - 8 * u, Paint.Align.CENTER,
                )
            }
        }
        val headTop = nielsenBottom + 6 * u
        val headH = 40 * u
        rowsTop = headTop + headH + 4 * u
        // Fill the remaining height so we don't leave a dead navy band under the last row.
        val avail = h - pad * 0.45f - rowsTop
        val minRow = 54 * u
        visibleRows = max(1, floor(avail / minRow).toInt())
        rowH = avail / visibleRows

        val msg = message
        if (msg != null || rowsList.isEmpty()) {
            text(canvas, msg ?: "LOADING GUIDE…", w / 2, (gridTop + h) / 2, 32 * u, yellow, true, w - 2 * pad, Paint.Align.CENTER)
            scheduleTick()
            return
        }

        if (followSelection) {
            if (selRow >= 0 && selRow < topRow) topRow = selRow
            if (selRow >= topRow + visibleRows) topRow = selRow - visibleRows + 1
        }
        topRow = topRow.coerceIn(0, max(0, rowsList.size - visibleRows))

        // time header — date follows the window you're looking at, not just "now"
        r.set(chanX0, headTop, gridX0 - gap, headTop + headH)
        fill.color = blue
        canvas.drawRoundRect(r, rad, rad, fill)
        text(canvas, dayFmt.format(Date(viewStart)).uppercase(Locale.US), r.left + 12 * u, r.bottom - 12 * u, 18 * u, yellow, true, r.width() - 16 * u)
        val cols = (spanMs / (30 * 60_000L)).toInt()
        val colW = (gridX1 - gridX0) / cols
        for (i in 0 until cols) {
            r.set(gridX0 + i * colW, headTop, gridX0 + (i + 1) * colW - gap, headTop + headH)
            fill.color = blue
            canvas.drawRoundRect(r, rad, rad, fill)
            text(canvas, fmt(viewStart + i * 30 * 60_000L), r.left + 10 * u, r.bottom - 12 * u, 20 * u, Color.WHITE, true, r.width() - 14 * u)
        }

        val viewEnd = viewStart + spanMs
        val gridBottom = rowsTop + visibleRows * rowH - gap

        // Vertical half-hour ticks behind the programs, so blocks clearly line up with the ruler.
        fill.color = Color.argb(55, 180, 200, 255)
        for (i in 0..cols) {
            val x = gridX0 + i * colW
            if (x in gridX0..gridX1) canvas.drawRect(x, rowsTop, x + 1.5f * u, gridBottom, fill)
        }

        // ---- pass 1: channel + program backgrounds (no text)
        for (vi in 0 until visibleRows) {
            val ri = topRow + vi
            val row = rowsList.getOrNull(ri) ?: break
            val y = rowsTop + vi * rowH
            val isSelRow = ri == selRow
            val isTuned = row.channel.id == tunedChannelId

            r.set(chanX0, y, gridX0 - gap, y + rowH - gap)
            fill.color = when {
                isSelRow -> Color.rgb(28, 70, 200)
                isTuned -> nowBlue
                else -> cellBlue
            }
            canvas.drawRoundRect(r, rad, rad, fill)
            if (isTuned || isSelRow) {
                fill.color = yellow
                canvas.drawRoundRect(RectF(r.left, r.top, r.left + 6 * u, r.bottom), rad, rad, fill)
            }
            drawRowPrograms(canvas, row, ri, y, now, viewEnd, gap, rad, cellBlue, nowBlue, emptyBlue, paintText = false)
        }

        // Now marker: only in the time ruler. No vertical line through the grid (it cut through titles).
        val nx = xOf(now)
        if (nx in gridX0..gridX1) {
            val col = ((now - viewStart) / (30 * 60_000L)).toInt().coerceIn(0, max(0, cols - 1))
            val cellLeft = gridX0 + col * colW
            val cellRight = gridX0 + (col + 1) * colW - gap
            if (nx > cellLeft + 2) {
                fill.color = Color.argb(50, 255, 255, 255)
                canvas.drawRect(cellLeft, headTop, min(nx, cellRight), headTop + headH, fill)
            }
            // Short tick on the underside of the ruler, not into the program rows.
            fill.color = Color.argb(220, 255, 255, 255)
            canvas.drawRect(nx - 1.5f * u, headTop + headH - 10 * u, nx + 1.5f * u, headTop + headH, fill)
            val path = android.graphics.Path()
            val cy = headTop + headH
            path.moveTo(nx, cy + 6 * u)
            path.lineTo(nx - 6 * u, cy)
            path.lineTo(nx + 6 * u, cy)
            path.close()
            canvas.drawPath(path, fill)
        }

        // ---- pass 2: text + focus ring
        for (vi in 0 until visibleRows) {
            val ri = topRow + vi
            val row = rowsList.getOrNull(ri) ?: break
            val y = rowsTop + vi * rowH
            val isSelRow = ri == selRow

            val numStr = row.channel.number.toString().padStart(numDigits, '0')
            val numSize = if (numDigits >= 3) 26 * u else 30 * u
            text(canvas, numStr, chanX0 + 12 * u, y + 40 * u, numSize, yellow, true, numColW)
            val textX = chanX0 + 12 * u + numColW
            val textMax = gridX0 - gap - textX - 14 * u
            text(canvas, row.channel.callsign, textX, y + 24 * u, 17 * u, Color.WHITE, true, textMax)
            text(canvas, row.channel.displayName().uppercase(Locale.US), textX, y + 45 * u, 13 * u, dim, false, textMax)

            drawRowPrograms(canvas, row, ri, y, now, viewEnd, gap, rad, cellBlue, nowBlue, emptyBlue, paintText = true)
        }

        // scroll hints, kept inside the overscan padding
        if (topRow > 0) text(canvas, "▲", w - pad / 2, rowsTop + 14 * u, 16 * u, yellow, true, pad, Paint.Align.CENTER)
        if (topRow + visibleRows < rowsList.size) text(canvas, "▼", w - pad / 2, h - pad * 0.55f, 16 * u, yellow, true, pad, Paint.Align.CENTER)

        scheduleTick()
    }

    private fun drawRowPrograms(
        canvas: Canvas,
        row: GuideRow,
        ri: Int,
        y: Float,
        now: Long,
        viewEnd: Long,
        gap: Float,
        rad: Float,
        cellBlue: Int,
        nowBlue: Int,
        emptyBlue: Int,
        paintText: Boolean,
    ) {
        val isSelRow = ri == selRow
        val cellH = rowH - gap

        fun cell(from: Long, to: Long, flushLeft: Boolean, flushRight: Boolean): RectF? {
            var x0 = max(xOf(from), gridX0)
            var x1 = min(xOf(to), gridX1)
            if (!flushLeft) x0 += gap / 2
            if (!flushRight) x1 -= gap / 2
            if (x1 - x0 < 3 * u) return null
            return RectF(x0, y, x1, y + cellH)
        }

        fun fillEmpty(from: Long, to: Long) {
            val box = cell(from, to, flushLeft = from <= viewStart, flushRight = to >= viewEnd) ?: return
            if (paintText) { debugGapCells++; return }
            fill.color = emptyBlue
            canvas.drawRoundRect(box, rad, rad, fill)
        }

        if (row.slots.isEmpty()) {
            val box = cell(viewStart, viewEnd, flushLeft = true, flushRight = true) ?: return
            if (!paintText) {
                fill.color = cellBlue
                canvas.drawRoundRect(box, rad, rad, fill)
            } else {
                // Same wording as the website: a channel with no tapes is off the air, not "TBA".
                val label = "OFF THE AIR" + (row.channel.tagline.takeIf { it.isNotBlank() }?.let { "  ·  $it" } ?: "")
                text(canvas, label, box.left + 10 * u, box.top + 36 * u, 18 * u, dim, false, box.width() - 20 * u)
            }
            return
        }

        var cursor = viewStart
        for ((si, s) in row.slots.withIndex()) {
            if (s.endMs <= viewStart || s.startMs >= viewEnd) continue
            if (s.startMs > cursor) fillEmpty(cursor, s.startMs)
            val box = cell(max(s.startMs, viewStart), min(s.endMs, viewEnd), flushLeft = s.startMs <= viewStart, flushRight = s.endMs >= viewEnd)
            if (box != null) {
                val selected = isSelRow && si == selSlot
                val onNow = s.contains(now)
                if (!paintText) {
                    fill.color = when { selected -> yellow; onNow -> nowBlue; else -> cellBlue }
                    canvas.drawRoundRect(box, rad, rad, fill)
                } else {
                    val bw = box.width()
                    val titleColor = if (selected) navy else Color.WHITE
                    val subColor = if (selected) navy else green
                    val padX = 10 * u
                    when {
                        bw < 44 * u -> {
                            // Only count whole tapes; a clipped edge of a show is expected to be thin.
                            if (s.startMs >= viewStart && s.endMs <= viewEnd) debugUntitledCells++
                            // A sliver (a few minutes): chevron only if it continues off-screen.
                            val mark = when {
                                s.startMs < viewStart -> "◀"
                                s.endMs > viewEnd -> "▶"
                                else -> ""
                            }
                            if (mark.isNotEmpty()) text(canvas, mark, box.centerX(), box.top + 36 * u, 16 * u, titleColor, true, bw - 4 * u, Paint.Align.CENTER)
                        }
                        bw < 128 * u -> {
                            debugTitledCells++
                            // Short tape: still name it (smaller, ellipsized) instead of a blank box.
                            // The full title is in the details panel when it is highlighted.
                            val prefix = if (s.startMs < viewStart) "◀ " else ""
                            val pad = 6 * u
                            text(canvas, prefix + s.program.title, box.left + pad, box.top + 26 * u, 15 * u, titleColor, true, bw - pad * 2)
                            if (bw >= 84 * u) {
                                val sub = if (onNow) "ON NOW" else fmt(s.startMs)
                                text(canvas, sub, box.left + pad, box.top + 46 * u, 12 * u, subColor, false, bw - pad * 2)
                            }
                        }
                        else -> {
                            debugTitledCells++
                            val prefix = if (s.startMs < viewStart) "◀ " else ""
                            val suffix = if (s.endMs > viewEnd) " ▶" else ""
                            text(canvas, prefix + s.program.title + suffix, box.left + padX, box.top + 26 * u, 20 * u, titleColor, true, bw - padX * 2)
                            if (bw >= 108 * u) {
                                val sub = (if (onNow) "ON NOW" else fmt(s.startMs)) + (s.program.episode?.let { " · $it" } ?: "")
                                text(canvas, sub, box.left + padX, box.top + 47 * u, 14 * u, subColor, false, bw - padX * 2)
                            }
                        }
                    }
                    if (selected) {
                        stroke.color = if (onNow) Color.rgb(255, 230, 80) else Color.rgb(255, 255, 255)
                        stroke.strokeWidth = 3 * u
                        canvas.drawRoundRect(box, rad, rad, stroke)
                    }
                }
            }
            cursor = max(cursor, s.endMs)
        }
        if (cursor < viewEnd) fillEmpty(cursor, viewEnd)
    }
}
