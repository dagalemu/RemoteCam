package com.example.remotecam.mobile

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TextView(this).apply {
            text = "RemoteCam (phone)\n\nStep 1: ping test.\nKeep this app installed, then tap Ping on your watch."
            gravity = Gravity.CENTER
            textSize = 18f
            setPadding(48, 48, 48, 48)
        })
    }
}
