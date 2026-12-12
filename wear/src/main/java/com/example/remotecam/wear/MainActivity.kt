package com.example.remotecam.wear

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.Inet4Address
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

const val PORT = 8080

class MainActivity : Activity() {

    private lateinit var selected: TextView
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private lateinit var manual: EditText

    private var phoneIp: String? = null
    @Volatile private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        selected = TextView(this).apply { text = "No phone selected"; textSize = 15f; gravity = Gravity.CENTER }
        status = TextView(this).apply { text = ""; textSize = 14f; gravity = Gravity.CENTER }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        manual = EditText(this).apply { hint = "Manual IP (if scan fails)"; setSingleLine(); textSize = 13f }

        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 24, 24, 24)
            addView(selected)
            addView(btn("Find phone") { scan() })
            addView(list)
            addView(status)
            addView(btn("START REC") { send("/start", 2500) })
            addView(btn("STOP REC") { send("/stop", 2500) })
            addView(btn("Status") { send("/status") })
            addView(manual)
            addView(btn("Use this IP") {
                val ip = manual.text.toString().trim()
                if (ip.isNotEmpty()) select(ip, "Manual")
            })
        }
        setContentView(ScrollView(this).apply { addView(column) })

        scan() // look for the phone automatically when the app opens
    }

    // ---------------- Finding phones ----------------

    /** First three numbers of the watch's Wi-Fi address, e.g. "192.168.43". */
    private fun localBase(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .sortedByDescending { it.name.startsWith("wlan") }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress?.substringBeforeLast('.')
    } catch (e: Exception) {
        null
    }

    private fun scan() {
        if (scanning) return
        val base = localBase()
        if (base == null) {
            status.text = "Not on Wi-Fi.\nConnect the watch to your phone's hotspot first."
            return
        }
        scanning = true
        list.removeAllViews()
        status.text = "Scanning $base.x ..."

        Thread {
            val found = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            val pool = Executors.newFixedThreadPool(64)
            for (i in 1..254) {
                val ip = "$base.$i"
                pool.execute {
                    try {
                        val c = URL("http://$ip:$PORT/name").openConnection() as HttpURLConnection
                        c.connectTimeout = 500
                        c.readTimeout = 800
                        val text = c.inputStream.bufferedReader().readText()
                        c.disconnect()
                        if (text.startsWith("RemoteCam:")) {
                            val name = text.removePrefix("RemoteCam:")
                            found.add(ip to name)
                            runOnUiThread { addPhone(ip, name) }
                        }
                    } catch (e: Exception) {
                        // nobody there
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(30, TimeUnit.SECONDS)
            scanning = false

            runOnUiThread {
                if (found.isEmpty()) {
                    status.text = "No RemoteCam phone found.\nOpen RemoteCam on the phone, check the hotspot, then tap Find phone."
                } else {
                    val saved = getSharedPreferences("cfg", Context.MODE_PRIVATE).getString("ip", null)
                    val pick = found.firstOrNull { it.first == saved } ?: found.singleOrNull()
                    if (pick != null) select(pick.first, pick.second)
                    else status.text = "Found ${found.size} phones. Tap yours."
                }
            }
        }.start()
    }

    private fun addPhone(ip: String, name: String) {
        list.addView(Button(this).apply {
            text = "$name\n$ip"
            setOnClickListener { select(ip, name) }
        })
    }

    private fun select(ip: String, name: String) {
        phoneIp = ip
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("ip", ip).apply()
        selected.text = "Phone: $name\n($ip)"
        status.text = "Ready ✅"
    }

    // ---------------- Commands ----------------

    private fun get(ip: String, path: String): String {
        val c = URL("http://$ip:$PORT$path").openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 3000
        val text = c.inputStream.bufferedReader().readText()
        c.disconnect()
        return text
    }

    private fun send(path: String, followUpMs: Long = 0L) {
        val ip = phoneIp
        if (ip == null) {
            status.text = "Pick a phone first (tap Find phone)"
            return
        }
        status.text = "Sending ..."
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
}
