package com.example.remotecam.mobile

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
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
import android.text.TextUtils
import android.util.LruCache
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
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

/** What the recordings grid is made of: a full-width date header or one video square. */
private sealed class Row {
    class Head(val text: String) : Row()
    class Cell(val clip: Clip) : Row()
}

/** What the avatar in the top corner is telling you. */
private enum class Kind { OK, REC, NO_WATCH, LOST, OFF, NO_CAM }

/** Videos are loaded this many at a time while you scroll. */
private const val PAGE = 30

/*
 * Colours follow the 60-30-10 rule:
 *   60%  C_BG       soft grey page background
 *   30%  C_SURFACE  white sheet / avatar, plus dark text on them
 *   10%  C_ACCENT   the one blue: buttons and the "!" badge
 * Green is a status colour only: the avatar ring when the watch is connected.
 */
private val C_BG = 0xFFF2F4F7.toInt()
private val C_SURFACE = 0xFFFFFFFF.toInt()
private val C_TEXT = 0xFF1B1F24.toInt()
private val C_SUB = 0xFF6A7079.toInt()
private val C_LINE = 0xFFE5E8EC.toInt()
private val C_OFF = 0xFFB0B5BC.toInt()
private val C_ACCENT = 0xFF0B6BCB.toInt()
private val C_GREEN = 0xFF2E9E5B.toInt()

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val thumbs = Executors.newFixedThreadPool(3)
    private val cache = LruCache<String, Bitmap>(120)
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    private lateinit var avatar: AvatarView
    private lateinit var watchText: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var emptyText: TextView
    private val adapter = GridAdapter()

    private val clips = mutableListOf<Clip>()
    private val rows = mutableListOf<Row>()
    private var loading = false
    private var endReached = false
    private var gen = 0

    private var lastStatus = ""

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
        setPadding(dp(18), dp(11), dp(18), dp(11))
        background = rounded(bg, 22)
        setOnClickListener { onClick() }
    }

    private fun lp(topDp: Int = 0) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(topDp) }

    // ============================ Screen ============================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RcState.syncMs = prefs.getInt("sync", 0)

        // --- header: app name on the left, watch avatar + name on the right ---
        avatar = AvatarView(this)
        watchText = label("", 14f, C_TEXT, true).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(130)
        }
        val watchBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(4), dp(2), dp(4))
            addView(watchText, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(10) })
            addView(avatar, LinearLayout.LayoutParams(dp(44), dp(44)))
            setOnClickListener { showSheet() }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(6))
            addView(label("RemoteCam", 26f, C_TEXT, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(watchBox)
        }

        // --- recordings grid with full-width date headers ---
        val lm = GridLayoutManager(this, 3)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) =
                if (rows.getOrNull(position) is Row.Head) 3 else 1
        }
        recycler = RecyclerView(this).apply {
            layoutManager = lm
            adapter = this@MainActivity.adapter
            isVerticalScrollBarEnabled = false      // no scrollbar: endless scrolling
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(14), 0, dp(14), dp(16))
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    val last = lm.findLastVisibleItemPosition()
                    if (rows.isNotEmpty() && last >= rows.size - 12) loadMore()
                }
            })
        }
        emptyText = label("No recordings yet.\nPress REC on your watch.", 14f, C_SUB).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val content = FrameLayout(this).apply {
            addView(recycler, FrameLayout.LayoutParams(-1, -1))
            addView(emptyText, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_BG)
            addView(header, lp())
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        })

        refreshHeader()
        if (!prefs.getBoolean("disabled", false)) enableServer()
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        reload()
        ui.postDelayed(poll, 1000)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(poll)
    }

    private val poll = object : Runnable {
        override fun run() {
            refreshHeader()
            val st = RcState.status
            if (st != lastStatus) {
                lastStatus = st
                if (st.startsWith("ready") || st.startsWith("error") || st == "stopped") reload()
            }
            ui.postDelayed(this, 1000)
        }
    }

    // ============================ Avatar and sheet ============================

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun kind(): Kind {
        val st = RcState.status
        return when {
            !hasCamera() -> Kind.NO_CAM
            !RcState.running -> Kind.OFF
            st == "recording" || st == "paused" || st == "starting" || st == "stopped" || st == "muxing" -> Kind.REC
            RcState.connected() -> Kind.OK
            RcState.everSeen -> Kind.LOST
            else -> Kind.NO_WATCH
        }
    }

    private fun watchName() = RcState.watchName.ifEmpty { "Watch" }

    /** Text shown next to the avatar. */
    private fun shortText(k: Kind): String {
        val st = RcState.status
        return when (k) {
            Kind.OK -> watchName()
            Kind.REC -> when (st) {
                "recording" -> "● ${mmss(RcState.recordedMs())}"
                "paused" -> "Paused ${mmss(RcState.recordedMs())}"
                "starting" -> "Starting…"
                else -> "Adding sound…"
            }
            Kind.NO_WATCH -> "No watch"
            Kind.LOST -> "Connection lost"
            Kind.OFF -> "Off"
            Kind.NO_CAM -> "Allow camera"
        }
    }

    private fun styleAvatar(a: AvatarView, k: Kind) {
        val green = k == Kind.OK || k == Kind.REC
        a.ringColor = if (green) C_GREEN else C_OFF
        a.badge = k == Kind.OFF || k == Kind.NO_CAM
        a.badgeColor = C_ACCENT
        a.inkColor = C_TEXT
        // the letter only once a watch has really connected; before that, a watch drawing
        val n = RcState.watchName
        a.letter = if (RcState.everSeen && n.isNotEmpty())
            n.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "" else ""
        a.setPulsing(k == Kind.REC && RcState.status == "recording")
        a.invalidate()
    }

    private fun refreshHeader() {
        val k = kind()
        styleAvatar(avatar, k)
        val t = shortText(k)
        if (watchText.text.toString() != t) watchText.text = t
        watchText.setTextColor(if (k == Kind.OK || k == Kind.REC) C_TEXT else C_SUB)
    }

    private fun showSheet() {
        val k = kind()
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
            background = GradientDrawable().apply {
                setColor(C_SURFACE)
                val r = dp(22).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }

        // top: avatar + title + sub line
        val av = AvatarView(this)
        styleAvatar(av, k)
        val (title, sub) = when (k) {
            Kind.OK, Kind.REC -> watchName() to "Connected"
            Kind.NO_WATCH -> "No watch" to "Waiting for the watch"
            Kind.LOST -> watchName() to "Connection lost"
            Kind.OFF -> "Remote camera is off" to ""
            Kind.NO_CAM -> "Camera not allowed" to ""
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 18f, C_TEXT, true))
            if (sub.isNotEmpty()) addView(label(sub, 13f, C_SUB), lp(topDp = 2))
        }
        col.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(av, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(texts, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) })
        }, lp())

        // body text
        when (k) {
            Kind.NO_WATCH, Kind.LOST -> col.addView(
                label(
                    "To connect:\n1.  Turn on the phone hotspot\n2.  Connect the watch to it\n" +
                        "3.  Open RemoteCam on the watch", 14f, C_TEXT
                ), lp(topDp = 16)
            )
            Kind.NO_CAM -> col.addView(
                label("The camera must be allowed to run in the background.", 14f, C_TEXT), lp(topDp = 16)
            )
            else -> {}
        }

        // details, only when the remote camera is really running
        if (k != Kind.OFF && k != Kind.NO_CAM) {
            col.addView(infoRow("Phone IP", phoneIp()), lp(topDp = 16))
            if (k == Kind.OK || k == Kind.REC) col.addView(infoRow("Camera", "Allowed"), lp(topDp = 8))

            // sound sync lives here so the watch stays clean
            val value = label("", 16f, C_TEXT, true).apply { gravity = Gravity.CENTER }
            fun paint() {
                val v = RcState.syncMs
                value.text = (if (v > 0) "+" else "") + "$v ms"
            }
            fun change(delta: Int) {
                RcState.syncMs += delta
                prefs.edit().putInt("sync", RcState.syncMs).apply()
                paint()
            }
            paint()
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("Sound sync", 14f, C_SUB), LinearLayout.LayoutParams(0, -2, 1f))
                addView(stepButton("−") { change(-50) }, LinearLayout.LayoutParams(dp(40), dp(40)))
                addView(value, LinearLayout.LayoutParams(dp(84), -2))
                addView(stepButton("+") { change(50) }, LinearLayout.LayoutParams(dp(40), dp(40)))
            }, lp(topDp = 12))
            col.addView(label("−  sound later      +  sound earlier", 11f, C_SUB).apply {
                gravity = Gravity.END
            }, lp(topDp = 2))
        }

        // the one button this state needs
        when (k) {
            Kind.OFF -> col.addView(pill("Enable remote camera", C_ACCENT, Color.WHITE) {
                prefs.edit().putBoolean("disabled", false).apply()
                enableServer()
                d.dismiss()
            }, lp(topDp = 20))
            Kind.NO_CAM -> col.addView(pill("Allow camera", C_ACCENT, Color.WHITE) {
                enableServer()
                d.dismiss()
            }, lp(topDp = 20))
            else -> col.addView(pill("Disable remote camera", C_LINE, C_TEXT) {
                prefs.edit().putBoolean("disabled", true).apply()
                stopService(Intent(this, ServerService::class.java))
                RcState.running = false
                RcState.status = "idle"
                refreshHeader()
                d.dismiss()
            }, lp(topDp = 20))
        }

        d.setContentView(col)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        d.show()
    }

    private fun infoRow(name: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(label(name, 14f, C_SUB), LinearLayout.LayoutParams(0, -2, 1f))
        addView(label(value, 14f, C_TEXT, true).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(0, -2, 2f))
    }

    private fun stepButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 20f
        setTextColor(C_TEXT)
        gravity = Gravity.CENTER
        background = rounded(C_LINE, 20)
        setOnClickListener { onClick() }
    }

    // ============================ Permissions and service ============================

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
        refreshHeader()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasCamera() && !prefs.getBoolean("disabled", false)) startServer()
        refreshHeader()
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
        rebuildRows()
        adapter.notifyDataSetChanged()
        emptyText.visibility = if (clips.isEmpty() && !loading) View.VISIBLE else View.GONE
    }

    // ============================ Date headers ============================

    private fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Today, Yesterday, "Mon 8 Dec" for this week, "November 2026" for older ones. */
    private fun sectionText(ms: Long): String {
        val days = Math.round((startOfDay(System.currentTimeMillis()) - startOfDay(ms)) / 86_400_000.0).toInt()
        return when {
            days <= 0 -> "Today"
            days == 1 -> "Yesterday"
            days < 7 -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(ms))
            else -> SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Date(ms))
        }
    }

    private fun rebuildRows() {
        rows.clear()
        var last = ""
        for (c in clips) {
            val h = sectionText(c.dateMs)
            if (h != last) {
                rows += Row.Head(h)
                last = h
            }
            rows += Row.Cell(c)
        }
    }

    // ============================ Grid ============================

    private class HeadHolder(val text: TextView) : RecyclerView.ViewHolder(text)
    private class CellHolder(root: View, val thumb: ImageView, val dur: TextView, val tag: TextView) :
        RecyclerView.ViewHolder(root)

    private inner class GridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Head) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 0) newHead() else newCell()

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Head -> (holder as HeadHolder).text.text = r.text
                is Row.Cell -> bindCell(holder as CellHolder, r.clip)
            }
        }
    }

    private fun newHead(): HeadHolder {
        val t = label("", 15f, C_SUB, true).apply {
            setPadding(dp(4), dp(18), dp(4), dp(6))
            layoutParams = RecyclerView.LayoutParams(-1, -2)
        }
        return HeadHolder(t)
    }

    private fun newCell(): CellHolder {
        // three squares per row; the recycler has 14dp padding on each side
        val side = (resources.displayMetrics.widthPixels - dp(28)) / 3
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
        val root = FrameLayout(this).apply {
            layoutParams = RecyclerView.LayoutParams(-1, side)
            addView(thumb, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
            addView(dur, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, dp(6), dp(6))
            })
            addView(tag, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
                setMargins(dp(6), dp(6), 0, 0)
            })
        }
        return CellHolder(root, thumb, dur, tag)
    }

    private fun bindCell(h: CellHolder, c: Clip) {
        h.dur.text = mmss(c.durMs)
        h.tag.visibility = if (c.hasSound) View.GONE else View.VISIBLE
        loadThumb(h.thumb, c)
        h.itemView.setOnClickListener { play(c) }
        h.itemView.setOnLongClickListener { showMenu(it, c); true }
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

    // ============================ Video actions ============================

    private fun showMenu(anchor: View, c: Clip) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add("Play")
        popup.menu.add("Share")
        popup.menu.add("Details")
        popup.menu.add("Delete")
        popup.setOnMenuItemClickListener {
            when (it.title.toString()) {
                "Play" -> play(c)
                "Share" -> share(c)
                "Details" -> details(c)
                "Delete" -> confirmDelete(c)
            }
            true
        }
        popup.show()
    }

    private fun whenText(ms: Long): String =
        SimpleDateFormat("EEE d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))

    private fun sizeText(b: Long): String =
        if (b >= 1_000_000) "${b / 1_000_000} MB" else "${maxOf(b / 1000, 1)} KB"

    private fun details(c: Clip) {
        AlertDialog.Builder(this)
            .setTitle("Details")
            .setMessage(
                "Recorded:  ${whenText(c.dateMs)}\nLength:  ${mmss(c.durMs)}\n" +
                    "Size:  ${sizeText(c.size)}\nSound:  ${if (c.hasSound) "yes" else "no"}"
            )
            .setPositiveButton("OK", null)
            .show()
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
