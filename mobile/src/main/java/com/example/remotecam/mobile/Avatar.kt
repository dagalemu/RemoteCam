package com.example.remotecam.mobile

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Round watch avatar: the first letter of the watch name (or a small watch drawing
 * when no name is known) inside a status ring.
 * Green ring = watch connected, grey ring = not connected, "!" badge = needs you.
 */
class AvatarView(ctx: Context) : View(ctx) {

    var ringColor = 0xFFB0B5BC.toInt()
    var letter = ""            // empty = draw a watch
    var badge = false
    var fillColor = 0xFFFFFFFF.toInt()
    var inkColor = 0xFF1B1F24.toInt()
    var badgeColor = 0xFF0B6BCB.toInt()

    private var pulseAlpha = 1f
    private var anim: ValueAnimator? = null
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setPulsing(on: Boolean) {
        if (on && anim == null) {
            anim = ValueAnimator.ofFloat(1f, 0.3f).apply {
                duration = 900
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { pulseAlpha = it.animatedValue as Float; invalidate() }
                start()
            }
        } else if (!on && anim != null) {
            anim?.cancel()
            anim = null
            pulseAlpha = 1f
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        anim?.cancel()
        anim = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2
        val cy = h / 2
        val r = minOf(w, h) / 2
        val ring = r * 0.12f

        p.style = Paint.Style.FILL
        p.color = fillColor
        c.drawCircle(cx, cy, r - ring, p)

        p.style = Paint.Style.STROKE
        p.strokeWidth = ring
        p.color = ringColor
        p.alpha = (255 * pulseAlpha).toInt()
        c.drawCircle(cx, cy, r - ring / 2, p)
        p.alpha = 255

        if (letter.isNotEmpty()) {
            p.style = Paint.Style.FILL
            p.color = inkColor
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = r * 0.95f
            c.drawText(letter, cx, cy - (p.descent() + p.ascent()) / 2, p)
        } else {
            // a simple watch: straps above and below, round face with hands
            p.color = inkColor
            p.style = Paint.Style.FILL
            val sw = r * 0.28f
            c.drawRoundRect(cx - sw, cy - r * 0.72f, cx + sw, cy - r * 0.3f, 4f, 4f, p)
            c.drawRoundRect(cx - sw, cy + r * 0.3f, cx + sw, cy + r * 0.72f, 4f, 4f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = r * 0.1f
            p.strokeCap = Paint.Cap.ROUND
            c.drawCircle(cx, cy, r * 0.36f, p)
            c.drawLine(cx, cy, cx, cy - r * 0.2f, p)
            c.drawLine(cx, cy, cx + r * 0.14f, cy + r * 0.06f, p)
        }

        if (badge) {
            val br = r * 0.32f
            val bx = w - br
            val by = h - br
            p.style = Paint.Style.FILL
            p.color = 0xFFFFFFFF.toInt()
            c.drawCircle(bx, by, br + 2f, p)
            p.color = badgeColor
            c.drawCircle(bx, by, br, p)
            p.color = 0xFFFFFFFF.toInt()
            p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.DEFAULT_BOLD
            p.textSize = br * 1.5f
            c.drawText("!", bx, by - (p.descent() + p.ascent()) / 2, p)
        }
    }
}
