package com.example.remotecam.mobile

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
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

        info = TextView(this).apply {
            textSize = 18f
            gravity = Gravity.CENTER
        }
        val enable = Button(this).apply {
            text = "Enable remote camera"
            setOnClickListener { enableServer() }
        }
        val disable = Button(this).apply {
            text = "Disable"
            setOnClickListener {
                stopService(Intent(this@MainActivity, ServerService::class.java))
                showInfo("Disabled")
            }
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
            addView(enable)
            addView(disable)
            addView(refresh)
        })

        enableServer()
    }

    private fun hasCamera() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun enableServer() {
        val missing = mutableListOf<String>()
        if (!hasCamera()) missing += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) missing += Manifest.permission.POST_NOTIFICATIONS

        if (hasCamera()) startServer()
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        showInfo()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCamera()) startServer()
        showInfo()
    }

    private fun startServer() {
        // Must be started while this screen is visible (Android rule for camera services).
        startForegroundService(Intent(this, ServerService::class.java))
    }

    private fun showInfo(extra: String = "") {
        val camText = if (hasCamera()) "Camera permission: OK" else "Camera permission: NOT GRANTED"
        info.text = "RemoteCam (phone)\n\n$camText\nServer port: $PORT\n\n" +
            "Your phone IP address(es):\n${getIps()}\n\n" +
            "Leave this app in Recents (don't swipe it away).\n$extra"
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
