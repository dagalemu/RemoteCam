package com.example.remotecam.wear

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

enum class Icon { REC, PAUSE, STOP, PLAY, GRID, GEAR, CHECK, CROSS, WARN, BACK, MINUS, PLUS }

/** A round icon button drawn with the Canvas, so it does not depend on fonts. */
class IconButton(ctx: Context, icon: Icon, var tint: Int = 0xFFFFFFFF.toInt(), var bg: Int = 0) : View(ctx) {

    var icon: Icon = icon
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2
        val r = minOf(w, h) / 2
        val u = r * 0.5f            // half-size of the glyph
        val sw = maxOf(r * 0.11f, 2f)

        if (bg != 0) {
            p.style = Paint.Style.FILL
            p.color = bg
            c.drawCircle(cx, cy, r, p)
        }
        p.color = tint
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = sw

        when (icon) {
            Icon.REC -> {
                p.style = Paint.Style.STROKE
                c.drawCircle(cx, cy, r - sw / 2, p)
                p.style = Paint.Style.FILL
                p.color = 0xFFE53935.toInt()
                c.drawCircle(cx, cy, r * 0.66f, p)
            }
            Icon.PAUSE -> {
                p.style = Paint.Style.FILL
                c.drawRoundRect(cx - u * 0.9f, cy - u, cx - u * 0.2f, cy + u, 3f, 3f, p)
                c.drawRoundRect(cx + u * 0.2f, cy - u, cx + u * 0.9f, cy + u, 3f, 3f, p)
            }
            Icon.STOP -> {
                p.style = Paint.Style.FILL
                c.drawRoundRect(cx - u * 0.9f, cy - u * 0.9f, cx + u * 0.9f, cy + u * 0.9f, 5f, 5f, p)
            }
            Icon.PLAY -> {
                p.style = Paint.Style.FILL
                val path = Path().apply {
                    moveTo(cx - u * 0.6f, cy - u)
                    lineTo(cx + u, cy)
                    lineTo(cx - u * 0.6f, cy + u)
                    close()
                }
                c.drawPath(path, p)
            }
            Icon.GRID -> {
                p.style = Paint.Style.STROKE
                val a = u * 1.05f
                c.drawRoundRect(cx - a, cy - a, cx + a, cy + a, 4f, 4f, p)
                val t = a / 3f
                c.drawLine(cx - t, cy - a, cx - t, cy + a, p)
                c.drawLine(cx + t, cy - a, cx + t, cy + a, p)
                c.drawLine(cx - a, cy - t, cx + a, cy - t, p)
                c.drawLine(cx - a, cy + t, cx + a, cy + t, p)
            }
            Icon.GEAR -> {
                p.style = Paint.Style.STROKE
                c.drawCircle(cx, cy, u * 0.55f, p)
                for (i in 0 until 8) {
                    val ang = Math.toRadians(i * 45.0)
                    val x1 = cx + (u * 0.85f * Math.cos(ang)).toFloat()
                    val y1 = cy + (u * 0.85f * Math.sin(ang)).toFloat()
                    val x2 = cx + (u * 1.2f * Math.cos(ang)).toFloat()
                    val y2 = cy + (u * 1.2f * Math.sin(ang)).toFloat()
                    c.drawLine(x1, y1, x2, y2, p)
                }
            }
            Icon.CHECK -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw * 1.6f
                val path = Path().apply {
                    moveTo(cx - u * 0.9f, cy)
                    lineTo(cx - u * 0.2f, cy + u * 0.7f)
                    lineTo(cx + u * 0.95f, cy - u * 0.7f)
                }
                c.drawPath(path, p)
            }
            Icon.CROSS -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw * 1.6f
                c.drawLine(cx - u * 0.8f, cy - u * 0.8f, cx + u * 0.8f, cy + u * 0.8f, p)
                c.drawLine(cx + u * 0.8f, cy - u * 0.8f, cx - u * 0.8f, cy + u * 0.8f, p)
            }
            Icon.WARN -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw * 1.4f
                val path = Path().apply {
                    moveTo(cx, cy - u * 1.1f)
                    lineTo(cx + u * 1.2f, cy + u * 0.9f)
                    lineTo(cx - u * 1.2f, cy + u * 0.9f)
                    close()
                }
                c.drawPath(path, p)
                c.drawLine(cx, cy - u * 0.4f, cx, cy + u * 0.2f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy + u * 0.55f, sw * 0.8f, p)
            }
            Icon.BACK -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw * 1.4f
                val path = Path().apply {
                    moveTo(cx + u * 0.4f, cy - u * 0.9f)
                    lineTo(cx - u * 0.5f, cy)
                    lineTo(cx + u * 0.4f, cy + u * 0.9f)
                }
                c.drawPath(path, p)
            }
            Icon.MINUS -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw * 1.4f
                c.drawLine(cx - u * 0.8f, cy, cx + u * 0.8f, cy, p)
            }
            Icon.PLUS -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw * 1.4f
                c.drawLine(cx - u * 0.8f, cy, cx + u * 0.8f, cy, p)
                c.drawLine(cx, cy - u * 0.8f, cx, cy + u * 0.8f, p)
            }
        }
    }
}

/**
 * 3x3 grid drawn on top of the preview. It only exists on the watch screen,
 * so it is never part of the recorded video.
 */
class GridOverlay(ctx: Context) : View(ctx) {

    var on: Boolean = true
        set(v) { field = v; invalidate() }

    private var imgW = 0
    private var imgH = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88FFFFFF.toInt()      // white, about 50% see-through
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    /** The grid follows the picture, not the whole box around it. */
    fun setImageSize(w: Int, h: Int) {
        if (w != imgW || h != imgH) {
            imgW = w
            imgH = h
            invalidate()
        }
    }

    override fun onDraw(c: Canvas) {
        if (!on) return
        val vw = width.toFloat()
        val vh = height.toFloat()
        var l = 0f
        var t = 0f
        var r = vw
        var b = vh
        if (imgW > 0 && imgH > 0) {
            val s = minOf(vw / imgW, vh / imgH)
            val dw = imgW * s
            val dh = imgH * s
            l = (vw - dw) / 2
            t = (vh - dh) / 2
            r = l + dw
            b = t + dh
        }
        val x1 = l + (r - l) / 3
        val x2 = l + (r - l) * 2 / 3
        val y1 = t + (b - t) / 3
        val y2 = t + (b - t) * 2 / 3
        c.drawLine(x1, t, x1, b, p)
        c.drawLine(x2, t, x2, b, p)
        c.drawLine(l, y1, r, y1, p)
        c.drawLine(l, y2, r, y2, p)
    }
}
