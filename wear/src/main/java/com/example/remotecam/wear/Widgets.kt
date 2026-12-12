package com.example.remotecam.wear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** Round buttons / icons drawn by code, so no image files or special fonts are needed. */
class IconButton(ctx: Context, private val kind: Int, private val bg: Int) : View(ctx) {

    companion object {
        const val REC = 0
        const val STOP = 1
        const val PAUSE = 2
        const val PLAY = 3
        const val GEAR = 4
        const val GRID = 5
    }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init { isClickable = true }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        alpha = if (pressed) 0.6f else 1f
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f

        if (bg != 0) {
            p.style = Paint.Style.FILL
            p.color = bg
            c.drawCircle(cx, cy, r, p)
        }
        p.style = Paint.Style.FILL
        p.color = 0xFFFFFFFF.toInt()

        when (kind) {
            REC -> c.drawCircle(cx, cy, r * 0.42f, p)
            STOP -> c.drawRect(cx - r * 0.33f, cy - r * 0.33f, cx + r * 0.33f, cy + r * 0.33f, p)
            PAUSE -> {
                c.drawRect(cx - r * 0.34f, cy - r * 0.38f, cx - r * 0.10f, cy + r * 0.38f, p)
                c.drawRect(cx + r * 0.10f, cy - r * 0.38f, cx + r * 0.34f, cy + r * 0.38f, p)
            }
            PLAY -> {
                val path = Path().apply {
                    moveTo(cx - r * 0.22f, cy - r * 0.40f)
                    lineTo(cx - r * 0.22f, cy + r * 0.40f)
                    lineTo(cx + r * 0.42f, cy)
                    close()
                }
                c.drawPath(path, p)
            }
            GEAR -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = r * 0.14f
                c.drawCircle(cx, cy, r * 0.30f, p)
                p.style = Paint.Style.FILL
                for (i in 0 until 8) {
                    c.save()
                    c.rotate(i * 45f, cx, cy)
                    c.drawRect(cx - r * 0.07f, cy - r * 0.62f, cx + r * 0.07f, cy - r * 0.42f, p)
                    c.restore()
                }
            }
            GRID -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = r * 0.09f
                val a = r * 0.6f
                c.drawRect(cx - a, cy - a, cx + a, cy + a, p)
                val t = a * 2 / 3f
                c.drawLine(cx - a + t, cy - a, cx - a + t, cy + a, p)
                c.drawLine(cx - a + 2 * t, cy - a, cx - a + 2 * t, cy + a, p)
                c.drawLine(cx - a, cy - a + t, cx + a, cy - a + t, p)
                c.drawLine(cx - a, cy - a + 2 * t, cx + a, cy - a + 2 * t, p)
            }
        }
    }
}

/** 3x3 guide lines drawn over the picture area of the live preview. */
class GridOverlay(ctx: Context) : View(ctx) {

    var show = true
    var aspect = 3f / 4f // width / height of the preview picture

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88FFFFFF.toInt()
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    override fun onDraw(c: Canvas) {
        if (!show || width == 0 || height == 0) return
        var w = width.toFloat()
        var h = w / aspect
        if (h > height) {
            h = height.toFloat()
            w = h * aspect
        }
        val l = (width - w) / 2f
        val t = (height - h) / 2f
        for (i in 1..2) {
            val x = l + w * i / 3f
            val y = t + h * i / 3f
            c.drawLine(x, t, x, t + h, p)
            c.drawLine(l, y, l + w, y, p)
        }
    }
}
