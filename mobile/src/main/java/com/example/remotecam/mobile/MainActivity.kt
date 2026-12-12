package com.example.remotecam.mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {

    private lateinit var info: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        info = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
        }
        val refresh = Button(this).apply {
            text = "Refresh IP"
            setOnClickListener { showInfo() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            addView(info)
            addView(refresh)
        })

        startForegroundService(Intent(this, ServerService::class.java))
        showInfo()
    }

    private fun showInfo() {
        info.text = "RemoteCam (phone)\n\nServer is running on port $PORT.\n\n" +
            "Your phone IP address(es):\n${getIps()}\n\n" +
            "Type the IP in the watch app and tap Ping."
    }

    private fun getIps(): String {
        val list = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { ni ->
                ni.inetAddresses.toList()
                    .filter { !it.isLoopbackAddress && it is Inet4Address }
                    .map { "${ni.name}: ${it.hostAddress}" }
            }
        } catch (e: Exception) {
            emptyList()
        }
        return if (list.isEmpty()) "none found - turn on Wi-Fi or hotspot" else list.joinToString("\n")
    }
}
