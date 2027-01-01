package com.slamvision.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

/**
 * BACK on live TV: one small menu instead of scrolling to On Demand.
 *   ON DEMAND | SEARCH ARCHIVE.ORG | FIND ANOTHER COPY | KEEP WATCHING | LEAVE
 * ON DEMAND is picked first, so BACK then OK lands in On Demand. BACK again keeps watching.
 * FIND ANOTHER COPY (only while a tape is on) searches Archive.org for other uploads of it: watch only.
 */
class ExitMenuView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    enum class Choice(val label: String) {
        ON_DEMAND("ON DEMAND"), SEARCH("SEARCH ARCHIVE.ORG"), FIND_COPY("FIND ANOTHER COPY"), KEEP_WATCHING("KEEP WATCHING"), LEAVE("LEAVE")
    }

    interface Listener {
        fun onExitMenuChoice(choice: Choice)
    }

    var listener: Listener? = null
    private var choices = BASE
    /** The search FIND ANOTHER COPY runs (null: no tape on, the choice is hidden). */
    var findQuery: String? = null
        private set
    private var pick = 0
    private var u = 1f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val hits = ArrayList<RectF>()
    private val navy = Color.rgb(8, 16, 48)
    private val yellow = Color.rgb(255, 214, 0)
    private val dim = Color.rgb(160, 180, 210)
    private val cyan = Color.rgb(143, 211, 255)
    private val idle = Color.rgb(20, 36, 80)

    fun show(find: String? = null) {
        findQuery = find?.trim()?.ifBlank { null }
        choices = if (findQuery != null) WITH_FIND else BASE
        pick = 0
        visibility = VISIBLE
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        invalidate()
    }

    fun selected(): Choice = choices[pick]
    internal fun debugChoices() = choices

    fun handleKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> { pick = (pick - 1).coerceAtLeast(0); invalidate() }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> { pick = (pick + 1).coerceAtMost(choices.lastIndex); invalidate() }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> listener?.onExitMenuChoice(selected())
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> listener?.onExitMenuChoice(Choice.KEEP_WATCHING)
            KeyEvent.KEYCODE_MENU -> listener?.onExitMenuChoice(Choice.ON_DEMAND)
            else -> return false
        }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val i = hits.indexOfFirst { it.contains(event.x, event.y) }
            listener?.onExitMenuChoice(if (i >= 0) choices[i] else Choice.KEEP_WATCHING)
            performClick()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun measure(s: String, size: Float): Float {
        tp.typeface = Fonts.bold(context); tp.textSize = size
        return tp.measureText(s)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean) {
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
        tp.textSize = size; tp.color = color; tp.textAlign = Paint.Align.CENTER
        c.drawText(s, x, y, tp)
    }

    @android.annotation.SuppressLint("DrawAllocation") // five buttons, one redraw per keypress
    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = min(h / 720f, w / 1280f)
        fill.color = Color.argb(180, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, fill)
        val labels = choices.map { it.label }
        val find = findQuery
        val size = (if (find != null) 17 else 19) * u
        val gap = 12 * u
        val pad = (if (find != null) 18 else 22) * u
        val widths = labels.map { measure(it, size) + 2 * pad }
        val rowW = widths.sum() + gap * (labels.size - 1)
        val boxW = rowW + 2 * 36 * u
        val extra = if (find != null) 30 * u else 0f
        val boxH = 210 * u + extra
        val left = (w - boxW) / 2
        val top = (h - boxH) / 2
        r.set(left, top, left + boxW, top + boxH)
        fill.color = navy
        canvas.drawRoundRect(r, 8 * u, 8 * u, fill)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 3 * u; fill.color = yellow
        canvas.drawRoundRect(r, 8 * u, 8 * u, fill)
        fill.style = Paint.Style.FILL
        text(canvas, "WHERE TO?", w / 2, top + 58 * u, 32 * u, yellow, true)
        if (find != null) {
            val tip = "BUFFERING OR WON'T PLAY?  FIND ANOTHER COPY LOOKS ON ARCHIVE.ORG FOR “${find.uppercase(java.util.Locale.US)}”"
            text(canvas, android.text.TextUtils.ellipsize(tip, tp.apply { textSize = 15 * u }, boxW - 48 * u, android.text.TextUtils.TruncateAt.END).toString(),
                w / 2, top + 90 * u, 15 * u, cyan, false)
        }
        hits.clear()
        var x = (w - rowW) / 2
        val by = top + 92 * u + extra
        labels.forEachIndexed { i, label ->
            val rr = RectF(x, by, x + widths[i], by + 52 * u)
            hits.add(rr)
            fill.color = if (i == pick) yellow else idle
            canvas.drawRoundRect(rr, 4 * u, 4 * u, fill)
            text(canvas, label, rr.centerX(), rr.centerY() + 7 * u, size, if (i == pick) navy else dim, true)
            x += widths[i] + gap
        }
        text(canvas, "◀ ▶ CHOOSE  ·  OK GO  ·  BACK KEEP WATCHING", w / 2, top + boxH - 26 * u, 15 * u, cyan, false)
    }

    companion object {
        private val BASE = listOf(Choice.ON_DEMAND, Choice.SEARCH, Choice.KEEP_WATCHING, Choice.LEAVE)
        private val WITH_FIND = listOf(Choice.ON_DEMAND, Choice.SEARCH, Choice.FIND_COPY, Choice.KEEP_WATCHING, Choice.LEAVE)
    }
}
