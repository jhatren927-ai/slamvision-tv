package com.slamvision.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Retro SMPTE-style colour bars with a NO SIGNAL card. */
class NoSignalView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var title: String = "NO SIGNAL"
        set(v) { field = v; invalidate() }
    var subtitle: String = ""
        set(v) { field = v; invalidate() }

    private val bars = intArrayOf(
        Color.rgb(192, 192, 192), Color.rgb(192, 192, 0), Color.rgb(0, 192, 192), Color.rgb(0, 192, 0),
        Color.rgb(192, 0, 192), Color.rgb(192, 0, 0), Color.rgb(0, 0, 192),
    )
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val u = h / 720f
        val bw = w / bars.size
        for (i in bars.indices) {
            fill.color = bars[i]
            canvas.drawRect(i * bw, 0f, (i + 1) * bw, h * 0.72f, fill)
        }
        fill.color = Color.rgb(16, 16, 24)
        canvas.drawRect(0f, h * 0.72f, w, h, fill)
        // card
        val cw = minOf(w * 0.7f, 760 * u); val ch = 200 * u
        rect.set((w - cw) / 2, (h - ch) / 2, (w + cw) / 2, (h + ch) / 2)
        fill.color = Color.argb(235, 0, 0, 0)
        canvas.drawRoundRect(rect, 10 * u, 10 * u, fill)
        fill.style = Paint.Style.STROKE; fill.strokeWidth = 3 * u; fill.color = Color.rgb(250, 204, 21)
        canvas.drawRoundRect(rect, 10 * u, 10 * u, fill)
        fill.style = Paint.Style.FILL
        text.typeface = Fonts.bold(context); text.color = Color.WHITE; text.textSize = 72 * u
        canvas.drawText(title, w / 2, rect.centerY() + 10 * u, text)
        if (subtitle.isNotEmpty()) {
            text.typeface = Fonts.regular(context); text.color = Color.rgb(250, 204, 21); text.textSize = 24 * u
            val s = android.text.TextUtils.ellipsize(subtitle, text, cw - 40 * u, android.text.TextUtils.TruncateAt.END).toString()
            canvas.drawText(s, w / 2, rect.centerY() + 62 * u, text)
        }
    }
}
