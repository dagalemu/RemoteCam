package com.example.remotecam.wear

import android.app.Activity
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.HttpURLConnection
import java.net.URL

class MainActivity : Activity() {

    private lateinit var ipBox: EditText
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)

        ipBox = EditText(this).apply {
            hint = "Phone IP"
            setSingleLine()
            textSize = 14f
            setText(prefs.getString("ip", null) ?: guessGateway())
        }
        status = TextView(this).apply {
            text = "Enter phone IP, tap Ping"
            gravity = Gravity.CENTER
            textSize = 14f
        }
        val button = Button(this).apply {
            text = "Ping phone"
            setOnClickListener { ping() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 24, 24, 24)
            addView(ipBox)
            addView(button)
            addView(status)
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun ping() {
        val ip = ipBox.text.toString().trim()
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("ip", ip).apply()
        status.text = "Pinging $ip ..."
        Thread {
            val result = try {
                val c = URL("http://$ip:8080/ping").openConnection() as HttpURLConnection
                c.connectTimeout = 3000
                c.readTimeout = 3000
                val text = c.inputStream.bufferedReader().readText()
                c.disconnect()
                "Phone replied: $text ✅"
            } catch (e: Exception) {
                "Failed: ${e.message}"
            }
            runOnUiThread { status.text = result }
        }.start()
    }

    /** When the watch is connected to the phone's hotspot, the phone is the gateway. */
    @Suppress("DEPRECATION")
    private fun guessGateway(): String = try {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val g = wm.dhcpInfo.gateway
        if (g == 0) "" else "${g and 0xff}.${(g shr 8) and 0xff}.${(g shr 16) and 0xff}.${(g shr 24) and 0xff}"
    } catch (e: Exception) {
        ""
    }
}
