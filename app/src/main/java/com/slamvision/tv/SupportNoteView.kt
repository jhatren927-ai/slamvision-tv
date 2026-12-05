package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import kotlin.math.min

/**
 * Full-screen "A Note from Justin" card: letter on the left, Ko-fi QR on the right,
 * overlaid on dimmed live TV. OK or BACK dismisses immediately.
 */
class SupportNoteView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    interface Listener {
        fun onClose()
    }

    var listener: Listener? = null
    private var u = 1f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    private val src = Rect()
    private val dst = RectF()
    private val bmpPaint = Paint()
    private val navy = Color.rgb(10, 16, 44)
    private val yellow = Color.rgb(250, 204, 21)
    private val paper = Color.rgb(236, 232, 222)
    private val cyan = Color.rgb(143, 211, 255)
    private val qr: Bitmap? = BitmapFactory.decodeResource(resources, R.drawable.kofi_qr)

    fun show() {
        visibility = VISIBLE
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        invalidate()
    }

    fun handleKey(keyCode: Int): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BUTTON_A -> listener?.onClose()
            else -> { /* swallow */ }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = min(h / 720f, w / 1000f)

        // Dim the live picture behind the card.
        fill.color = Color.argb(168, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, fill)

        val boxW = min(w * 0.90f, 1720 * u)
        val boxH = min(h * 0.90f, 1240 * u)
        val left = (w - boxW) / 2
        val top = (h - boxH) / 2
        val pad = 48 * u
        val rad = 10 * u

        r.set(left, top, left + boxW, top + boxH)
        fill.color = navy
        canvas.drawRoundRect(r, rad, rad, fill)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 2 * u
        fill.color = Color.argb(200, 250, 204, 21)
        canvas.drawRoundRect(r, rad, rad, fill)
        fill.style = Paint.Style.FILL

        val qrSize = 280 * u
        val qrColW = qrSize + 48 * u
        val textRight = left + boxW - pad - qrColW - 36 * u
        val textW = textRight - (left + pad)
        val titleSize = 38 * u
        val bodySize = 24 * u
        val bodyLead = 36 * u
        val thanksSize = 26 * u
        val thanksLead = 38 * u
        val paraGap = 26 * u
        val btnH = 44 * u
        val btnReserve = pad + btnH + 28 * u

        fun drawText(s: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean, maxW: Float, align: Paint.Align = Paint.Align.LEFT) {
            tp.typeface = if (bold) Fonts.bold(context) else Fonts.regular(context)
            tp.textSize = size
            tp.color = color
            tp.textAlign = align
            canvas.drawText(s, x, y, tp)
        }

        val last = SupportNote.PARAGRAPHS.lastIndex
        val wrapped = SupportNote.PARAGRAPHS.mapIndexed { i, para ->
            val size = if (i == last) thanksSize else bodySize
            wrap(para, textW, size)
        }
        // Title, rule, paragraphs. Use this height to vertically center the letter
        // so the shorter copy doesn't sit in a top-heavy clump.
        var letterH = titleSize + 16 * u + 2.5f * u + 36 * u
        wrapped.forEachIndexed { i, lines ->
            val lead = if (i == last) thanksLead else bodyLead
            letterH += lines.size * lead
            if (i < last) letterH += paraGap
        }
        val contentTop = top + pad
        val contentBot = top + boxH - btnReserve
        val letterTop = contentTop + ((contentBot - contentTop - letterH) / 2f).coerceAtLeast(8 * u)

        var y = letterTop + titleSize
        drawText(SupportNote.TITLE, left + pad, y, titleSize, yellow, true, textW)

        y += 16 * u
        fill.color = Color.argb(160, 250, 204, 21)
        canvas.drawRect(left + pad, y, left + pad + 120 * u, y + 2.5f * u, fill)

        y += 36 * u
        SupportNote.PARAGRAPHS.forEachIndexed { i, _ ->
            val color = if (i == last) yellow else paper
            val size = if (i == last) thanksSize else bodySize
            val lead = if (i == last) thanksLead else bodyLead
            wrapped[i].forEach { line ->
                drawText(line, left + pad, y, size, color, i == last, textW)
                y += lead
            }
            if (i < last) y += paraGap
        }

        val qrLeft = left + boxW - pad - qrSize
        val qrBlockH = qrSize + 14 * u + 44 * u
        val qrTop = contentTop + ((contentBot - contentTop - qrBlockH) / 2f).coerceAtLeast(8 * u)
        r.set(qrLeft - 14 * u, qrTop - 14 * u, qrLeft + qrSize + 14 * u, qrTop + qrSize + 14 * u)
        fill.color = Color.WHITE
        canvas.drawRoundRect(r, 8 * u, 8 * u, fill)
        qr?.let { bmp ->
            src.set(0, 0, bmp.width, bmp.height)
            dst.set(qrLeft, qrTop, qrLeft + qrSize, qrTop + qrSize)
            canvas.drawBitmap(bmp, src, dst, bmpPaint)
        }
        drawText(Support.SHORT, qrLeft + qrSize / 2, qrTop + qrSize + 44 * u, 22 * u, yellow, true, qrSize + 40 * u, Paint.Align.CENTER)

        val btnLabel = SupportNote.HINT
        tp.typeface = Fonts.bold(context)
        tp.textSize = 20 * u
        val btnW = tp.measureText(btnLabel) + 44 * u
        val btnLeft = left + pad
        val btnTop = top + boxH - pad - btnH
        r.set(btnLeft, btnTop, btnLeft + btnW, btnTop + btnH)
        fill.color = yellow
        canvas.drawRoundRect(r, 6 * u, 6 * u, fill)
        drawText(btnLabel, r.centerX(), btnTop + 30 * u, 20 * u, navy, true, btnW, Paint.Align.CENTER)
    }

    private fun wrap(s: String, maxW: Float, size: Float): List<String> {
        tp.typeface = Fonts.regular(context)
        tp.textSize = size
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
