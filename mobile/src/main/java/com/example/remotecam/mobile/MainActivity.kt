package com.example.remotecam.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.Formatter
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private data class Rec(val id: Long, val name: String, val dateSec: Long, val durMs: Long, val size: Long) {
        fun uri(): Uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
    }

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(2)

    private lateinit var cardBg: GradientDrawable
    private lateinit var cardTitle: TextView
    private lateinit var cardSub: TextView
    private lateinit var cardBtn: Button
    private lateinit var listBox: LinearLayout
    private var lastState = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val poll = object : Runnable {
        override fun run() {
            updateCard()
            if (RecState.state != lastState) {
                lastState = RecState.state
                loadList()
            }
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val title = TextView(this).apply { text = "RemoteCam"; textSize = 26f; setTextColor(Color.BLACK) }

        cardBg = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xFFEAEAEA.toInt()) }
        cardTitle = TextView(this).apply { textSize = 20f; setTextColor(Color.BLACK) }
        cardSub = TextView(this).apply { textSize = 14f; setTextColor(0xFF444444.toInt()) }
        cardBtn = Button(this)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg
            setPadding(dp(16), dp(14), dp(16), dp(10))
            addView(cardTitle)
            addView(cardSub)
            addView(cardBtn)
        }

        val heading = TextView(this).apply {
            text = "Recent recordings"
            textSize = 18f
            setTextColor(Color.BLACK)
            setPadding(0, dp(20), 0, dp(8))
        }
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val album = Button(this).apply {
            text = "Open full album"
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, MediaStore.Video.Media.EXTERNAL_CONTENT_URI))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "No gallery app found", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
            addView(title)
            addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            addView(heading)
            addView(listBox)
            addView(album)
        }
        setContentView(ScrollView(this).apply { addView(column) })

        enableServer()
    }

    override fun onResume() {
        super.onResume()
        lastState = ""
        ui.post(poll)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(poll)
    }

    // ------------------------------------------------------------------ status card

    private fun hasCamera() =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun updateCard() {
        val st = RecState.state
        cardBtn.visibility = View.VISIBLE
        when {
            !hasCamera() -> {
                cardBg.setColor(0xFFFFE9CC.toInt())
                cardTitle.text = "🟠 Camera permission needed"
                cardSub.text = "Allow the camera so the watch can record."
                cardBtn.text = "Allow camera"
                cardBtn.setOnClickListener { enableServer() }
            }
            !RecState.serviceRunning -> {
                cardBg.setColor(0xFFEAEAEA.toInt())
                cardTitle.text = "⚪ Not running"
                cardSub.text = "The watch cannot reach this phone."
                cardBtn.text = "Enable remote camera"
                cardBtn.setOnClickListener { enableServer() }
            }
            st == "recording" -> {
                cardBg.setColor(0xFFFFD9D9.toInt())
                cardTitle.text = "🔴 Recording from watch  ${mmss(RecState.elapsedMs())}"
                cardSub.text = "Keep this phone with you."
                cardBtn.visibility = View.GONE
            }
            st == "paused" -> {
                cardBg.setColor(0xFFFFE9CC.toInt())
                cardTitle.text = "⏸ Paused  ${mmss(RecState.elapsedMs())}"
                cardSub.text = "Resume or stop on the watch."
                cardBtn.visibility = View.GONE
            }
            st == "stopped" || st == "muxing" -> {
                cardBg.setColor(0xFFFFE9CC.toInt())
                cardTitle.text = "⏳ Adding sound…"
                cardSub.text = "Almost done."
                cardBtn.visibility = View.GONE
            }
            else -> {
                cardBg.setColor(0xFFDFF5E1.toInt())
                cardTitle.text = "🟢 Armed"
                cardSub.text = "Phone IP:\n${getIps()}"
                cardBtn.text = "Disable"
                cardBtn.setOnClickListener {
                    stopService(Intent(this, ServerService::class.java))
                }
            }
        }
    }

    // ------------------------------------------------------------------ recordings list

    private fun queryRecs(): List<Rec> {
        val out = mutableListOf<Rec>()
        try {
            val proj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE
            )
            contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj,
                "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("Movies/RemoteCam%"),
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < 20) {
                    out.add(Rec(c.getLong(0), c.getString(1) ?: "", c.getLong(2), c.getLong(3), c.getLong(4)))
                }
            }
        } catch (e: Exception) {
            // no access
        }
        return out
    }

    private fun loadList() {
        io.execute {
            val recs = queryRecs()
            ui.post { showRecs(recs) }
        }
    }

    private fun showRecs(recs: List<Rec>) {
        listBox.removeAllViews()
        if (recs.isEmpty()) {
            listBox.addView(TextView(this).apply {
                text = "No recordings yet.\nPress REC on your watch."
                textSize = 15f
                setTextColor(0xFF666666.toInt())
                setPadding(0, dp(8), 0, dp(8))
            })
            return
        }
        recs.forEach { listBox.addView(row(it), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }) }
    }

    private fun whenText(sec: Long): String {
        val d = Date(sec * 1000)
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(d)
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { time = d }
        val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
        val dayDiff = now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && dayDiff == 0 -> "Today $time"
            sameYear && dayDiff == 1 -> "Yesterday $time"
            else -> SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(d)
        }
    }

    private fun row(r: Rec): View {
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0xFFDDDDDD.toInt())
        }
        thumbs.execute {
            try {
                val bmp = contentResolver.loadThumbnail(r.uri(), Size(240, 240), null)
                ui.post { thumb.setImageBitmap(bmp) }
            } catch (e: Exception) {
                // no thumbnail
            }
        }

        val line1 = TextView(this).apply { text = whenText(r.dateSec); textSize = 16f; setTextColor(Color.BLACK) }
        val line2 = TextView(this).apply {
            text = "${mmss(r.durMs)} · ${Formatter.formatShortFileSize(this@MainActivity, r.size)}"
            textSize = 13f
            setTextColor(0xFF666666.toInt())
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
            addView(line1)
            addView(line2)
            if (!r.name.contains("_sound")) {
                addView(TextView(this@MainActivity).apply {
                    text = "No sound"
                    textSize = 12f
                    setTextColor(0xFFC62828.toInt())
                })
            }
        }

        val more = TextView(this).apply {
            text = "···"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            setPadding(dp(10), 0, dp(10), 0)
        }
        more.setOnClickListener { v ->
            PopupMenu(this, v).apply {
                menu.add("Share")
                menu.add("Delete")
                setOnMenuItemClickListener { item ->
                    when (item.title.toString()) {
                        "Share" -> share(r)
                        "Delete" -> confirmDelete(r)
                    }
                    true
                }
            }.show()
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(thumb, LinearLayout.LayoutParams(dp(80), dp(80)))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            addView(more, LinearLayout.LayoutParams(-2, dp(80)))
            setOnClickListener { play(r) }
        }
    }

    private fun play(r: Rec) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(r.uri(), "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            Toast.makeText(this, "No video player found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(r: Rec) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, r.uri())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(i, "Share video"))
    }

    private fun confirmDelete(r: Rec) {
        AlertDialog.Builder(this)
            .setMessage("Delete this video?")
            .setPositiveButton("Delete") { _, _ ->
                try {
                    contentResolver.delete(r.uri(), null, null)
                } catch (e: Exception) {
                    Toast.makeText(this, "Could not delete: ${e.message}", Toast.LENGTH_SHORT).show()
                }
                loadList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ server + permissions

    private fun enableServer() {
        val missing = mutableListOf<String>()
        if (!hasCamera()) missing += Manifest.permission.CAMERA
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) missing += Manifest.permission.POST_NOTIFICATIONS

        if (hasCamera()) startServer()
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCamera()) startServer()
    }

    private fun startServer() {
        // Must be started while this screen is visible (Android rule for camera services).
        startForegroundService(Intent(this, ServerService::class.java))
    }

    private fun getIps(): String {
        val list = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { ni ->
                ni.inetAddresses.toList()
                    .filter { !it.isLoopbackAddress && it is Inet4Address }
                    .map { it.hostAddress }
            }
        } catch (e: Exception) {
            emptyList()
        }
        return if (list.isEmpty()) "none - turn on Wi-Fi or hotspot" else list.joinToString("\n")
    }
}
