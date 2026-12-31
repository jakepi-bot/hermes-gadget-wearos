package dev.hermesgadget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** Small pixel-font label using the official 5x7 Hermes Gadget glyphs. */
class PixelLabelView(context: Context, text: String, private val scale: Int, private val color: Int) : View(context) {
    private val paint = Paint().apply {
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val content: String = text

    init {
        contentDescription = text
        paint.color = color
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = PixelFont.lineWidth(content, scale)
        val h = PixelFont.GLYPH_H * scale
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        paint.color = color
        val x = (width - PixelFont.lineWidth(content, scale)) / 2
        val y = (height - PixelFont.GLYPH_H * scale) / 2
        PixelFont.draw(canvas, content, x, y, scale, paint)
    }
}
