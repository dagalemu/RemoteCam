package com.example.remotecam.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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

private data class Clip(
    val uri: Uri,
    val name: String,
    val dateMs: Long,
    val durMs: Long,
    val size: Long
)

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val thumbs = Executors.newFixedThreadPool(2)
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    private lateinit var cardTitle: TextView
    private lateinit var cardSub: TextView
    private lateinit var cardBtn: TextView
    private lateinit var cardBox: LinearLayout
    private lateinit var listBox: LinearLayout
    private lateinit var emptyText: TextView

    private var lastStatus = ""
    private var lastShown = ""

    private val C_GREEN = 0xFF2E7D32.toInt()
    private val C_ORANGE = 0xFFEF6C00.toInt()
    private val C_RED = 0xFFD32F2F.toInt()
    private val C_BLUE = 0xFF1565C0.toInt()
    private val C_GREY = 0xFF757575.toInt()
    private val C_TEXT = 0xFF202124.toInt()
    private val C_SUB = 0xFF6B6F76.toInt()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun text(s: String, sp: Float, color: Int = C_TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pill(label: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = rounded(color, 22)
        setOnClickListener { onClick() }
    }

    // ============================ Screen ============================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        cardTitle = text("", 20f, C_TEXT, true)
        cardSub = text("", 14f, C_SUB)
        cardBtn = pill("", C_GREY) {}
        cardBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = rounded(Color.WHITE)
            addView(cardTitle)
            addView(cardSub, lp(topDp = 4))
            addView(cardBtn, lp(topDp = 12))
        }

        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.WHITE)
        }
        emptyText = text("No recordings yet.\nPress REC on your watch.", 14f, C_SUB).apply {
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(28), dp(16), dp(28))
        }

        val album = pill("Open full album", C_BLUE) { openAlbum() }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(24))
            addView(text("RemoteCam", 26f, C_TEXT, true))
            addView(cardBox, lp(topDp = 14))
            addView(text("Recent recordings", 16f, C_TEXT, true), lp(topDp = 22))
            addView(listBox, lp(topDp = 8))
            addView(album, lp(topDp = 14).apply { gravity = Gravity.CENTER_HORIZONTAL })
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFFF1F3F4.toInt())
            addView(column)
        })

        if (!prefs.getBoolean("disabled", false)) enableServer()
    }

    private fun lp(topDp: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(topDp) }

    override fun onResume() {
        super.onResume()
        refreshCard()
        loadList()
        ui.postDelayed(poll, 1000)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(poll)
    }

    private val poll = object : Runnable {
        override fun run() {
            refreshCard()
            val st = RcState.status
            if (st != lastStatus) {
                lastStatus = st
                if (st.startsWith("ready") || st.startsWith("error") || st == "stopped") loadList()
            }
            ui.postDelayed(this, 1000)
        }
    }

    // ============================ Status card ============================

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun setCard(color: Int, title: String, sub: String, btn: String?, action: () -> Unit = {}) {
        val key = "$color|$title|$sub|$btn"
        if (key == lastShown) return
        lastShown = key
        cardTitle.text = "●  $title"
        cardTitle.setTextColor(color)
        cardSub.text = sub
        cardSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        if (btn == null) {
            cardBtn.visibility = View.GONE
        } else {
            cardBtn.visibility = View.VISIBLE
            cardBtn.text = btn
            cardBtn.background = rounded(color, 22)
            cardBtn.setOnClickListener { action() }
        }
    }

    private fun refreshCard() {
        val st = RcState.status
        when {
            !hasCamera() -> setCard(
                C_ORANGE, "Camera permission needed",
                "The camera can only run in the background if you allow it once.",
                "Allow camera"
            ) { enableServer() }

            !RcState.running -> setCard(
                C_GREY, "Not running", "Remote camera is off.", "Enable remote camera"
            ) {
                prefs.edit().putBoolean("disabled", false).apply()
                enableServer()
            }

            st == "recording" -> setCard(C_RED, "Recording from watch  ${mmss(RcState.recordedMs())}", "", null)
            st == "paused" -> setCard(C_ORANGE, "Paused  ${mmss(RcState.recordedMs())}", "", null)
            st == "starting" -> setCard(C_RED, "Starting camera…", "", null)
            st == "stopped" || st == "muxing" -> setCard(C_BLUE, "Adding sound…", "", null)

            else -> setCard(
                C_GREEN, "Armed",
                "Phone IP  ${phoneIp()}\nLeave this app in Recents (don't swipe it away).",
                "Disable"
            ) {
                prefs.edit().putBoolean("disabled", true).apply()
                stopService(Intent(this, ServerService::class.java))
                RcState.running = false
                RcState.status = "idle"
            }
        }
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
        refreshCard()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCamera() && !prefs.getBoolean("disabled", false)) startServer()
        refreshCard()
    }

    private fun startServer() {
        // Must be started while this screen is visible (Android rule for camera services).
        startForegroundService(Intent(this, ServerService::class.java))
    }

    private fun phoneIp(): String {
        val all = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { ni ->
                ni.inetAddresses.toList()
                    .filter { !it.isLoopbackAddress && it is Inet4Address }
                    .map { ni.name to (it.hostAddress ?: "") }
            }
        } catch (e: Exception) {
            emptyList()
        }
        val wifi = all.filter {
            it.first.startsWith("wlan") || it.first.startsWith("ap") ||
                it.first.startsWith("swlan") || it.first.startsWith("eth")
        }
        val pick = (wifi.ifEmpty { all }).map { it.second }
        return if (pick.isEmpty()) "none - turn on hotspot or Wi-Fi" else pick.joinToString(", ")
    }

    // ============================ Recordings list ============================

    private fun queryClips(): List<Clip> {
        val out = mutableListOf<Clip>()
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
                    val id = c.getLong(0)
                    out += Clip(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI.buildUpon()
                            .appendPath(id.toString()).build(),
                        c.getString(1) ?: "video",
                        c.getLong(2) * 1000L,
                        c.getLong(3),
                        c.getLong(4)
                    )
                }
            }
        } catch (e: Exception) {
            // show an empty list
        }
        return out
    }

    private fun loadList() {
        val clips = queryClips()
        listBox.removeAllViews()
        if (clips.isEmpty()) {
            listBox.addView(emptyText.also { (it.parent as? ViewGroup)?.removeView(it) })
            return
        }
        clips.forEachIndexed { i, c ->
            if (i > 0) listBox.addView(View(this).apply {
                setBackgroundColor(0xFFE3E5E8.toInt())
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            })
            listBox.addView(row(c))
        }
    }

    private fun whenText(ms: Long): String {
        val now = Calendar.getInstance()
        val then = Calendar.getInstance().apply { timeInMillis = ms }
        val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
        val sameYear = now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
        val diff = now.get(Calendar.DAY_OF_YEAR) - then.get(Calendar.DAY_OF_YEAR)
        return when {
            sameYear && diff == 0 -> "Today $time"
            sameYear && diff == 1 -> "Yesterday $time"
            else -> SimpleDateFormat("d MMM  HH:mm", Locale.getDefault()).format(Date(ms))
        }
    }

    private fun sizeText(b: Long): String =
        if (b >= 1_000_000) "${b / 1_000_000} MB" else "${maxOf(b / 1000, 1)} KB"

    private fun row(c: Clip): View {
        val thumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = rounded(0xFFCFD3D8.toInt(), 10)
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72))
        }
        thumbs.execute {
            try {
                val bmp: Bitmap = contentResolver.loadThumbnail(c.uri, Size(240, 240), null)
                runOnUiThread { thumb.setImageBitmap(bmp) }
            } catch (e: Exception) {
                // keep the grey box
            }
        }

        val titleLine = text(whenText(c.dateMs), 16f, C_TEXT, true)
        val tag = if (!c.name.contains("_sound")) "   · No sound" else ""
        val info = text("${mmss(c.durMs)} · ${sizeText(c.size)}$tag", 13f, if (tag.isEmpty()) C_SUB else C_ORANGE)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleLine)
            addView(info, lp(topDp = 2))
        }

        val more = TextView(this).apply {
            text = "⋮"
            textSize = 24f
            setTextColor(C_SUB)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(56))
            setOnClickListener { v ->
                val popup = PopupMenu(this@MainActivity, v)
                popup.menu.add("Share")
                popup.menu.add("Delete")
                popup.apply {
                    setOnMenuItemClickListener {
                        when (it.title.toString()) {
                            "Share" -> share(c)
                            "Delete" -> confirmDelete(c)
                        }
                        true
                    }
                    show()
                }
            }
        }

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(4), dp(10))
            addView(thumb)
            addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = dp(12)
            })
            addView(more)
            setOnClickListener { play(c) }
        }
    }

    private fun play(c: Clip) {
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(c.uri, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            Toast.makeText(this, "No video player found", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share(c: Clip) {
        try {
            val send = Intent(Intent.ACTION_SEND).setType("video/mp4")
                .putExtra(Intent.EXTRA_STREAM, c.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Share video"))
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot share this video", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmDelete(c: Clip) {
        AlertDialog.Builder(this)
            .setTitle("Delete this video?")
            .setMessage(whenText(c.dateMs))
            .setPositiveButton("Delete") { _, _ -> delete(c) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun delete(c: Clip) {
        try {
            contentResolver.delete(c.uri, null, null)
            loadList()
        } catch (e: SecurityException) {
            // The video is not owned by this install: Android asks the user to allow it.
            try {
                val sender = if (Build.VERSION.SDK_INT >= 30) {
                    MediaStore.createDeleteRequest(contentResolver, listOf(c.uri)).intentSender
                } else {
                    (e as? RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
                }
                if (sender != null) startIntentSenderForResult(sender, 42, null, 0, 0, 0)
                else Toast.makeText(this, "Cannot delete this video", Toast.LENGTH_SHORT).show()
            } catch (e2: Exception) {
                Toast.makeText(this, "Cannot delete this video", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 42) loadList()
    }

    private fun openAlbum() {
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_GALLERY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            try {
                startActivity(
                    Intent(Intent.ACTION_VIEW)
                        .setDataAndType(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "vnd.android.cursor.dir/video")
                )
            } catch (e2: Exception) {
                Toast.makeText(this, "Open your Gallery app and look for the RemoteCam album", Toast.LENGTH_LONG).show()
            }
        }
    }
}
