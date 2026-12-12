package com.example.remotecam

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** The centered [Cam] [Recorder] switch shared by both screens of the one app. */
object Tabs {
    const val CAM = 0
    const val RECORDER = 1

    /** The Cam side needs Android 10+ (saving into the Gallery, thumbnails). */
    fun camSupported() = Build.VERSION.SDK_INT >= 29

    private fun isWatch(ctx: Context) =
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH) ||
            ctx.resources.configuration.smallestScreenWidthDp < 300

    /** Last tab used; on the very first start a watch opens Recorder and a phone opens Cam. */
    fun startTab(ctx: Context): Int {
        val saved = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE).getInt("tab", -1)
        val t = if (saved >= 0) saved else if (isWatch(ctx)) RECORDER else CAM
        return if (t == CAM && !camSupported()) RECORDER else t
    }

    fun switchTo(act: Activity, tab: Int) {
        if (tab == CAM && !camSupported()) {
            Toast.makeText(act, "Cam needs Android 10 or newer", Toast.LENGTH_SHORT).show()
            return
        }
        act.getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putInt("tab", tab).apply()
        val cls = if (tab == CAM) CamActivity::class.java else RecorderActivity::class.java
        act.startActivity(
            Intent(act, cls).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        )
        act.overridePendingTransition(0, 0)
    }

    fun build(act: Activity, current: Int, dark: Boolean, compact: Boolean): View {
        val density = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val track = if (dark) 0xFF262626.toInt() else 0xFFE5E8EC.toInt()
        val idle = if (dark) 0xFF9AA0A6.toInt() else 0xFF6A7079.toInt()
        val accent = 0xFF0B6BCB.toInt()

        fun seg(label: String, tab: Int) = TextView(act).apply {
            val on = tab == current
            text = label
            textSize = if (compact) 12f else 14f
            gravity = Gravity.CENTER
            setTextColor(if (on) Color.WHITE else idle)
            setTypeface(typeface, if (on) Typeface.BOLD else Typeface.NORMAL)
            val h = dp(if (compact) 14 else 22)
            val v = dp(if (compact) 4 else 7)
            setPadding(h, v, h, v)
            if (on) background = GradientDrawable().apply {
                setColor(accent)
                cornerRadius = dp(20).toFloat()
            }
            setOnClickListener { if (!on) switchTo(act, tab) }
        }

        val group = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(3), dp(3), dp(3), dp(3))
            background = GradientDrawable().apply {
                setColor(track)
                cornerRadius = dp(22).toFloat()
            }
            addView(seg("Cam", CAM))
            addView(seg("Recorder", RECORDER))
        }
        return LinearLayout(act).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(if (compact) 2 else 6))
            addView(group)
        }
    }
}
