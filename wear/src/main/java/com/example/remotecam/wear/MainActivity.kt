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
            text = "Enter phone IP"
            gravity = Gravity.CENTER
            textSize = 15f
        }

        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 24, 24, 24)
            addView(ipBox)
            addView(status)
            addView(btn("Ping") { send("/ping") })
            addView(btn("START REC") { send("/start", followUpMs = 2500) })
            addView(btn("STOP REC") { send("/stop", followUpMs = 2500) })
            addView(btn("Status") { send("/status") })
        }
        setContentView(ScrollView(this).apply { addView(column) })
    }

    private fun get(ip: String, path: String): String {
        val c = URL("http://$ip:8080$path").openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 3000
        val text = c.inputStream.bufferedReader().readText()
        c.disconnect()
        return text
    }

    private fun send(path: String, followUpMs: Long = 0L) {
        val ip = ipBox.text.toString().trim()
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("ip", ip).apply()
        status.text = "Sending $path ..."
        Thread {
            var result = try { get(ip, path) } catch (e: Exception) { "Failed: ${e.message}" }
            if (followUpMs > 0 && !result.startsWith("Failed")) {
                Thread.sleep(followUpMs)
                result = try { get(ip, "/status") } catch (e: Exception) { "Failed: ${e.message}" }
            }
            val shown = when {
                result.startsWith("recording") -> "🔴 $result"
                result.startsWith("saved") -> "✅ $result"
                result.startsWith("error") || result.startsWith("Failed") -> "❌ $result"
                else -> result
            }
            runOnUiThread { status.text = shown }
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
