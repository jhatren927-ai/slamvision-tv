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

/** 10-foot "Support SlamVision" panel with a Ko-fi QR. Never shown during playback on its own. */
class SupportView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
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
    private val bmpPaint = Paint() // no filter: keep QR modules crisp when scaled
    private val navy = Color.rgb(8, 16, 48)
    private val yellow = Color.rgb(255, 214, 0)
    private val dim = Color.rgb(160, 180, 210)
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
            else -> { /* swallow so the guide underneath doesn't move */ }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        u = min(h / 720f, w / 1000f)
        fill.color = Color.argb(180, 0, 0, 0)
        canvas.drawRect(0f, 0f, w, h, fill)

        val boxW = min(w * 0.52f, 820 * u)
        val qrSize = 280 * u
        val pad = 36 * u
        val body = "Love the channel? Scan to chip in on Ko-fi. Keeps the tapes rolling."
        val lines = wrap(body, boxW - 2 * pad, 20 * u).take(2)
        val qrTopOff = pad + 70 * u + lines.size * 26 * u + 18 * u
        val urlOff = qrTopOff + qrSize + 36 * u
        val hintOff = urlOff + 36 * u
        val boxH = hintOff + pad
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

        text("SUPPORT SLAMVISION", left + pad, top + pad + 32 * u, 32 * u, yellow, true, boxW - 2 * pad)
        lines.forEachIndexed { i, line ->
            text(line, left + pad, top + pad + 70 * u + i * 26 * u, 20 * u, Color.WHITE, false, boxW - 2 * pad)
        }

        val qrTop = top + qrTopOff
        val qrLeft = left + (boxW - qrSize) / 2
        r.set(qrLeft - 8 * u, qrTop - 8 * u, qrLeft + qrSize + 8 * u, qrTop + qrSize + 8 * u)
        fill.color = Color.WHITE
        canvas.drawRoundRect(r, 6 * u, 6 * u, fill)
        qr?.let { bmp ->
            src.set(0, 0, bmp.width, bmp.height)
            dst.set(qrLeft, qrTop, qrLeft + qrSize, qrTop + qrSize)
            canvas.drawBitmap(bmp, src, dst, bmpPaint)
        }

        text(Support.SHORT, left + boxW / 2, top + urlOff, 22 * u, yellow, true, boxW - 2 * pad, Paint.Align.CENTER)
        text("BACK  CLOSE", left + boxW / 2, top + hintOff, 16 * u, cyan, false, boxW - 2 * pad, Paint.Align.CENTER)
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
