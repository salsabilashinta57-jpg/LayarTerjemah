package com.layarterjemah

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View

data class Item(val box: Rect, val text: String, val bg: Int, val fg: Int)

/**
 * Menutup teks asli dengan warna latar yang diambil dari gambar (putih untuk balon,
 * gelap untuk kotak gelap), lalu menaruh terjemahan di tengahnya.
 * Ukuran huruf menyesuaikan, dan kotak yang bertabrakan digeser.
 */
class ResultView(ctx: Context, private val items: List<Item>) : View(ctx) {

    private class Placed(val cover: RectF, val rect: RectF, val layout: StaticLayout, val bg: Int)

    private var cache: List<Placed>? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = 0x66808080
    }

    private fun fit(text: String, fg: Int, w: Int, maxH: Int, maxSize: Float, minSize: Float): StaticLayout? {
        var size = maxSize
        while (size >= minSize) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = fg
                textSize = size
            }
            val l = StaticLayout.Builder.obtain(text, 0, text.length, tp, w)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
            if (l.height <= maxH) return l
            size -= 2f
        }
        return null
    }

    private fun build(ox: Int, oy: Int): List<Placed> {
        val placed = ArrayList<Placed>()
        val taken = ArrayList<RectF>()
        val pad = 6
        val maxW = width - 12
        for (item in items.sortedBy { it.box.top }) {
            val box = Rect(item.box)
            box.offset(-ox, -oy)

            val base = maxOf(box.width() + 2 * pad, 90).coerceAtMost(maxW)
            var w = base
            var layout: StaticLayout? = null
            for (f in floatArrayOf(1f, 1.3f, 1.7f, 2.2f, 3f)) {
                w = minOf((base * f).toInt(), maxW)
                layout = fit(item.text, item.fg, w - 2 * pad, box.height() + 2 * pad, 40f, 20f)
                if (layout != null || w >= maxW) break
            }
            if (layout == null) {
                w = minOf(maxOf(base * 2, 220), maxW)
                layout = fit(item.text, item.fg, w - 2 * pad, Int.MAX_VALUE, 16f, 16f) ?: continue
            }
            val lh = layout.height + 2 * pad

            val left = (box.centerX() - w / 2f).coerceIn(6f, maxOf(6f, width - 6f - w))
            val top = (box.centerY() - lh / 2f).coerceIn(0f, maxOf(0f, height - lh.toFloat()))
            val r = RectF(left, top, left + w, top + lh)

            for (iter in 0 until 6) {
                val hit = taken.firstOrNull { RectF.intersects(it, r) } ?: break
                val down = hit.bottom + 2f - r.top
                val up = r.bottom - (hit.top - 2f)
                if (down <= up) r.offset(0f, down) else r.offset(0f, -up)
            }
            if (r.bottom > height) r.offset(0f, height - r.bottom)
            if (r.top < 0f) r.offset(0f, -r.top)

            taken.add(RectF(r))
            val cover = RectF(box.left - 3f, box.top - 3f, box.right + 3f, box.bottom + 3f)
            placed.add(Placed(cover, r, layout, item.bg))
        }
        return placed
    }

    override fun onDraw(canvas: Canvas) {
        if (cache == null) {
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            cache = build(loc[0], loc[1])
        }
        for (p in cache!!) {
            fill.color = p.bg
            canvas.drawRoundRect(p.cover, 6f, 6f, fill)
            canvas.drawRoundRect(p.rect, 10f, 10f, fill)
            canvas.drawRoundRect(p.rect, 10f, 10f, stroke)
            canvas.save()
            canvas.translate(p.rect.left + 6f, p.rect.top + 6f)
            p.layout.draw(canvas)
            canvas.restore()
        }
    }
}
