package com.example.remotecam.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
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
) {
    val hasSound get() = name.contains("_sound")
}

/** Videos are loaded this many at a time while you scroll. */
private const val PAGE = 30

/*
 * Colours follow the 60-30-10 rule:
 *   60%  C_BG       soft grey page background
 *   30%  C_SURFACE  white cards, rows, plus dark text on them
 *   10%  C_ACCENT   the one blue: buttons, active toggle, status dot
 */
private val C_BG = 0xFFF2F4F7.toInt()
private val C_SURFACE = 0xFFFFFFFF.toInt()
private val C_TEXT = 0xFF1B1F24.toInt()
private val C_SUB = 0xFF6A7079.toInt()
private val C_LINE = 0xFFE5E8EC.toInt()
private val C_OFF = 0xFFB0B5BC.toInt()
private val C_ACCENT = 0xFF0B6BCB.toInt()

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
    private val cache = LruCache<String, Bitmap>(120)
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    private lateinit var cardTitle: TextView
    private lateinit var cardSub: TextView
    private lateinit var cardBtn: TextView
    private lateinit var tabList: TextView
    private lateinit var tabGrid: TextView
    private lateinit var countText: TextView
    private lateinit var listView: ListView
    private lateinit var gridView: GridView
    private lateinit var emptyText: TextView
    private val listAdapter = ClipAdapter(false)
    private val gridAdapter = ClipAdapter(true)

    private val clips = mutableListOf<Clip>()
    private var loading = false
    private var endReached = false
    private var gen = 0
    private var gridMode = false

    private var lastStatus = ""
    private var lastShown = ""

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int = 16) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun label(s: String, sp: Float, color: Int = C_TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pill(text: String, bg: Int, fg: Int, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 15f
        setTextColor(fg)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(9), dp(18), dp(9))
        background = rounded(bg, 22)
        setOnClickListener { onClick() }
    }

    private fun lp(topDp: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(topDp) }

    // ============================ Screen ============================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gridMode = prefs.getBoolean("grid", false)

        // --- status card ---
        cardTitle = label("", 18f, C_TEXT, true)
        cardSub = label("", 13f, C_SUB)
        cardBtn = pill("", C_ACCENT, Color.WHITE) {}
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(C_SURFACE)
            addView(cardTitle)
            addView(cardSub, lp(topDp = 3))
            addView(cardBtn, lp(topDp = 10))
        }

        // --- List | Grid toggle ---
        tabList = tab("List") { setMode(false) }
        tabGrid = tab("Grid") { setMode(true) }
        val toggle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(C_SURFACE, 20)
            setPadding(dp(3), dp(3), dp(3), dp(3))
            addView(tabList)
            addView(tabGrid)
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("RemoteCam", 26f, C_TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle)
        }

        countText = label("Recordings", 15f, C_SUB, true)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(18), dp(16), dp(8))
            addView(titleRow, lp())
            addView(card, lp(topDp = 14))
            addView(countText, lp(topDp = 16))
        }

        // --- the two views of the same data ---
        val scroll = object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) {}
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                if (total > 0 && first + visible >= total - 8) loadMore()
            }
        }

        listView = ListView(this).apply {
            adapter = listAdapter
            divider = ColorDrawable(C_LINE)
            dividerHeight = 1
            selector = ColorDrawable(0)
            setBackgroundColor(C_SURFACE)
            setOnScrollListener(scroll)
        }
        gridView = GridView(this).apply {
            adapter = gridAdapter
            numColumns = 3
            horizontalSpacing = dp(4)
            verticalSpacing = dp(4)
            selector = ColorDrawable(0)
            setOnScrollListener(scroll)
        }
        emptyText = label("No recordings yet.\nPress REC on your watch.", 14f, C_SUB).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        val content = FrameLayout(this).apply {
            addView(listView, FrameLayout.LayoutParams(-1, -1).apply {
                setMargins(dp(16), 0, dp(16), 0)
            })
            addView(gridView, FrameLayout.LayoutParams(-1, -1).apply {
                setMargins(dp(16), 0, dp(16), 0)
            })
            addView(emptyText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            addView(header, lp())
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        })

        setMode(gridMode)
        if (!prefs.getBoolean("disabled", false)) enableServer()
    }

    private fun tab(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(6), dp(16), dp(6))
        setOnClickListener { onClick() }
    }

    private fun setMode(grid: Boolean) {
        gridMode = grid
        prefs.edit().putBoolean("grid", grid).apply()
        listView.visibility = if (grid) View.GONE else View.VISIBLE
        gridView.visibility = if (grid) View.VISIBLE else View.GONE
        fun style(t: TextView, on: Boolean) {
            t.setTextColor(if (on) Color.WHITE else C_SUB)
            t.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
            t.background = if (on) rounded(C_ACCENT, 17) else ColorDrawable(0)
        }
        style(tabList, !grid)
        style(tabGrid, grid)
    }

    override fun onResume() {
        super.onResume()
        refreshCard()
        reload()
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
                if (st.startsWith("ready") || st.startsWith("error") || st == "stopped") reload()
            }
            ui.postDelayed(this, 1000)
        }
    }

    // ============================ Status card ============================

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun setCard(
        dot: Int, title: String, sub: String, btn: String?,
        primary: Boolean = true, action: () -> Unit = {}
    ) {
        val key = "$dot|$title|$sub|$btn"
        if (key == lastShown) return
        lastShown = key
        val sp = SpannableString("●  $title")
        sp.setSpan(ForegroundColorSpan(dot), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        cardTitle.text = sp
        cardSub.text = sub
        cardSub.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
        if (btn == null) {
            cardBtn.visibility = View.GONE
        } else {
            cardBtn.visibility = View.VISIBLE
            cardBtn.text = btn
            cardBtn.setTextColor(if (primary) Color.WHITE else C_TEXT)
            cardBtn.background = rounded(if (primary) C_ACCENT else C_LINE, 22)
            cardBtn.setOnClickListener { action() }
        }
    }

    private fun refreshCard() {
        val st = RcState.status
        when {
            !hasCamera() -> setCard(
                C_OFF, "Camera permission needed",
                "Allow it once so the camera can run in the background.",
                "Allow camera"
            ) { enableServer() }

            !RcState.running -> setCard(
                C_OFF, "Not running", "Remote camera is off.", "Enable remote camera"
            ) {
                prefs.edit().putBoolean("disabled", false).apply()
                enableServer()
            }

            st == "recording" -> setCard(C_ACCENT, "Recording from watch  ${mmss(RcState.recordedMs())}", "", null)
            st == "paused" -> setCard(C_ACCENT, "Paused  ${mmss(RcState.recordedMs())}", "", null)
            st == "starting" -> setCard(C_ACCENT, "Starting camera…", "", null)
            st == "stopped" || st == "muxing" -> setCard(C_ACCENT, "Adding sound…", "", null)

            else -> setCard(
                C_ACCENT, "Armed",
                "Phone IP  ${phoneIp()}\nLeave this app in Recents (don't swipe it away).",
                "Disable", primary = false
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

    // ============================ Loading videos in pages ============================

    /** One page of videos from Movies/RemoteCam, newest first. */
    private fun queryPage(offset: Int, limit: Int): List<Clip> {
        val out = mutableListOf<Clip>()
        try {
            val proj = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.DURATION,
                MediaStore.Video.Media.SIZE
            )
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("Movies/RemoteCam%"))
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "date_added DESC, _id DESC")
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                putInt(ContentResolver.QUERY_ARG_OFFSET, offset)
            }
            contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, args, null)?.use { c ->
                while (c.moveToNext()) {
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
            // an empty page ends the list
        }
        return out
    }

    /** Starts again from the top, but keeps as many videos loaded as were already on screen. */
    private fun reload() {
        val n = maxOf(clips.size, PAGE)
        val myGen = ++gen
        loading = true
        endReached = false
        io.execute {
            val page = queryPage(0, n)
            runOnUiThread {
                if (myGen != gen) return@runOnUiThread
                clips.clear()
                clips.addAll(page)
                endReached = page.size < n
                loading = false
                changed()
            }
        }
    }

    /** Called while scrolling near the end: fetches the next page only. */
    private fun loadMore() {
        if (loading || endReached) return
        loading = true
        val myGen = gen
        val offset = clips.size
        io.execute {
            val page = queryPage(offset, PAGE)
            runOnUiThread {
                if (myGen != gen) return@runOnUiThread
                clips.addAll(page)
                endReached = page.size < PAGE
                loading = false
                changed()
            }
        }
    }

    private fun changed() {
        listAdapter.notifyDataSetChanged()
        gridAdapter.notifyDataSetChanged()
        emptyText.visibility = if (clips.isEmpty() && !loading) View.VISIBLE else View.GONE
        countText.text = when {
            clips.isEmpty() -> "Recordings"
            endReached -> "Recordings · ${clips.size}"
            else -> "Recordings · ${clips.size}+"
        }
    }

    // ============================ Adapter (list rows and grid cells) ============================

    private inner class ClipAdapter(val grid: Boolean) : BaseAdapter() {
        override fun getCount() = clips.size
        override fun getItem(position: Int) = clips[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val c = clips[position]
            return if (grid) gridCell(c, convertView) else listRow(c, convertView)
        }
    }

    private fun loadThumb(iv: ImageView, c: Clip) {
        val key = c.uri.toString()
        iv.tag = key
        val hit = cache.get(key)
        if (hit != null) {
            iv.setImageBitmap(hit)
            return
        }
        iv.setImageDrawable(null)
        thumbs.execute {
            try {
                val bmp = contentResolver.loadThumbnail(c.uri, Size(256, 256), null)
                cache.put(key, bmp)
                runOnUiThread { if (iv.tag == key) iv.setImageBitmap(bmp) }
            } catch (e: Exception) {
                // keep the empty box
            }
        }
    }

    private class RowHolder(
        val thumb: ImageView, val title: TextView, val info: TextView, val more: TextView
    )

    private fun listRow(c: Clip, convert: View?): View {
        val root: View
        val h: RowHolder
        if (convert != null) {
            root = convert
            h = convert.tag as RowHolder
        } else {
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(C_LINE, 10)
                clipToOutline = true
            }
            val title = label("", 16f, C_TEXT, true)
            val info = label("", 13f, C_SUB)
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(title)
                addView(info, lp(topDp = 2))
            }
            val more = TextView(this).apply {
                text = "⋮"
                textSize = 24f
                setTextColor(C_SUB)
                gravity = Gravity.CENTER
            }
            root = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(2), dp(10))
                addView(thumb, LinearLayout.LayoutParams(dp(72), dp(72)))
                addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
                addView(more, LinearLayout.LayoutParams(dp(44), dp(56)))
            }
            h = RowHolder(thumb, title, info, more)
            root.tag = h
        }
        h.title.text = whenText(c.dateMs)
        h.info.text = "${mmss(c.durMs)} · ${sizeText(c.size)}" + if (c.hasSound) "" else " · No sound"
        loadThumb(h.thumb, c)
        h.more.setOnClickListener { showMenu(it, c) }
        root.setOnClickListener { play(c) }
        return root
    }

    private class CellHolder(val thumb: ImageView, val dur: TextView, val tag: TextView)

    private fun gridCell(c: Clip, convert: View?): View {
        val side = (resources.displayMetrics.widthPixels - dp(32) - dp(8)) / 3
        val root: View
        val h: CellHolder
        if (convert != null) {
            root = convert
            h = convert.tag as CellHolder
        } else {
            val thumb = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = rounded(C_LINE, 8)
                clipToOutline = true
            }
            fun badge() = TextView(this).apply {
                textSize = 11f
                setTextColor(Color.WHITE)
                setPadding(dp(6), dp(2), dp(6), dp(2))
                background = rounded(0x99000000.toInt(), 8)
            }
            val dur = badge()
            val tag = badge().apply { text = "No sound" }
            root = FrameLayout(this).apply {
                addView(thumb, FrameLayout.LayoutParams(-1, -1))
                addView(dur, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                    setMargins(0, 0, dp(4), dp(4))
                })
                addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                    setMargins(dp(4), dp(4), 0, 0)
                })
            }
            h = CellHolder(thumb, dur, tag)
            root.tag = h
        }
        root.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, side)
        h.dur.text = mmss(c.durMs)
        h.tag.visibility = if (c.hasSound) View.GONE else View.VISIBLE
        loadThumb(h.thumb, c)
        root.setOnClickListener { play(c) }
        root.setOnLongClickListener { showMenu(it, c); true }
        return root
    }

    private fun showMenu(anchor: View, c: Clip) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Play")
        popup.menu.add("Share")
        popup.menu.add("Delete")
        popup.setOnMenuItemClickListener {
            when (it.title.toString()) {
                "Play" -> play(c)
                "Share" -> share(c)
                "Delete" -> confirmDelete(c)
            }
            true
        }
        popup.show()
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
            else -> SimpleDateFormat("d MMM yyyy  HH:mm", Locale.getDefault()).format(Date(ms))
        }
    }

    private fun sizeText(b: Long): String =
        if (b >= 1_000_000) "${b / 1_000_000} MB" else "${maxOf(b / 1000, 1)} KB"

    // ============================ Row actions ============================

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
            reload()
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
        if (requestCode == 42) reload()
    }
}
