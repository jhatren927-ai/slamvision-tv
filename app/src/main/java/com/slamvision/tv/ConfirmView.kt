package com.slamvision.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import kotlin.math.min

/** TV-friendly confirm box used for "Wrong channel?" and similar yes/no prompts. */
class ConfirmView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    interface Listener {
        fun onConfirm()
        fun onCancel()
    }

    var listener: Listener? = null
    var headline = "WRONG CHANNEL?"
    var body = ""
    var okLabel = "OK  REPORT"
    var cancelLabel = "BACK  CANCEL"
    private var focusOk = true
    private var u = 1f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val navy = Color.rgb(8, 16, 48)
    private val yellow = Color.rgb(255, 214, 0)
    private val dim = Color.rgb(160, 180, 210)

    fun showPrompt(headline: String, body: String, already: Boolean = false) {
        this.headline = headline
        this.body = body
        if (already) {
            okLabel = "OK  CLOSE"
            cancelLabel = ""
            focusOk = true
        } else {
            okLabel = "OK  REPORT"
            cancelLabel = "BACK  CANCEL"
            focusOk = false // CANCEL is the default; REPORT takes a deliberate move
        }
        visibility = VISIBLE
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        invalidate()
    }

    fun isReportFocused(): Boolean = focusOk && cancelLabel.isNotEmpty()

    fun handleKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (cancelLabel.isNotEmpty()) { focusOk = !focusOk; invalidate() }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> if (focusOk && cancelLabel.isNotEmpty()) listener?.onConfirm() else listener?.onCancel()
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> listener?.onCancel()
            else -> return false
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = min(h / 720f, w / 1000f)
        fill.color = Color.argb(180, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, fill)
        val boxW = min(w * 0.62f, 920 * u)
        val pad = 36 * u
        val lines = wrap(body, boxW - 2 * pad, 20 * u).take(3)
        val bodyStart = 88 * u
        val bodyStep = 28 * u
        val lastBody = bodyStart + (lines.size - 1).coerceAtLeast(0) * bodyStep
        val by = lastBody + 52 * u
        val boxH = by + 16 * u + 22 * u
        val left = (w - boxW) / 2
        val top = (h - boxH) / 2
        r.set(left, top, left + boxW, top + boxH)
        fill.color = navy
        canvas.drawRoundRect(r, 8 * u, 8 * u, fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 3 * u
        fill.color = yellow
        canvas.drawRoundRect(r, 8 * u, 8 * u, fill)
        fill.style = Paint.Style.FILL

        fun text(s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean, maxW: Float, align: Paint.Align = Paint.Align.LEFT) {
            tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
            tp.textSize = size; tp.color = color; tp.textAlign = align
            canvas.drawText(s, x, y, tp)
        }

        text(headline, left + pad, top + 56 * u, 32 * u, yellow, true, boxW - 2 * pad)
        lines.forEachIndexed { i, line ->
            text(line, left + pad, top + bodyStart + i * bodyStep, 20 * u, Color.WHITE, false, boxW - 2 * pad)
        }
        if (cancelLabel.isEmpty()) {
            val okW = measure(okLabel, 18 * u, true) + 36 * u
            r.set(left + pad, top + by - 28 * u, left + pad + okW, top + by + 12 * u)
            fill.color = yellow
            canvas.drawRoundRect(r, 4 * u, 4 * u, fill)
            text(okLabel, r.centerX(), top + by, 18 * u, navy, true, okW, Paint.Align.CENTER)
        } else {
            val okW = measure(okLabel, 18 * u, true) + 36 * u
            val cancelW = measure(cancelLabel, 18 * u, true) + 36 * u
            r.set(left + pad, top + by - 28 * u, left + pad + okW, top + by + 12 * u)
            fill.color = if (focusOk) yellow else Color.rgb(20, 36, 80)
            canvas.drawRoundRect(r, 4 * u, 4 * u, fill)
            text(okLabel, r.centerX(), top + by, 18 * u, if (focusOk) navy else dim, true, okW, Paint.Align.CENTER)
            val cx = left + pad + okW + 20 * u
            r.set(cx, top + by - 28 * u, cx + cancelW, top + by + 12 * u)
            fill.color = if (!focusOk) yellow else Color.rgb(20, 36, 80)
            canvas.drawRoundRect(r, 4 * u, 4 * u, fill)
            text(cancelLabel, r.centerX(), top + by, 18 * u, if (!focusOk) navy else dim, true, cancelW, Paint.Align.CENTER)
        }
    }

    private fun measure(s: String, size: Float, bold: Boolean): Float {
        tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
        tp.textSize = size
        return tp.measureText(s)
    }

    private fun wrap(s: String, maxW: Float, size: Float): List<String> {
        tp.typeface = Fonts.regular(context); tp.textSize = size
        if (s.isBlank() || tp.measureText(s) <= maxW) return listOf(s)
        val words = s.split(" ")
        val lines = ArrayList<String>()
        var cur = ""
        for (w in words) {
            val next = if (cur.isEmpty()) w else "$cur $w"
            if (tp.measureText(next) <= maxW) cur = next
            else { if (cur.isNotEmpty()) lines.add(cur); cur = w }
        }
        if (cur.isNotEmpty()) lines.add(cur)
        return lines
    }
}
