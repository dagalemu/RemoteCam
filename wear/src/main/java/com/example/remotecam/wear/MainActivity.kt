package com.example.remotecam.wear

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

const val PORT = 8080

private const val C_BG = 0xFF000000.toInt()
private const val C_TEXT = 0xFFFFFFFF.toInt()
private const val C_DIM = 0xFF9AA0A6.toInt()
private const val C_CARD = 0xFF262626.toInt()
private const val C_RED = 0xFFE53935.toInt()
private const val C_GREEN = 0xFF43A047.toInt()
private const val C_AMBER = 0xFFFFB300.toInt()
private const val C_ACCENT = 0xFF1E88E5.toInt()
private const val C_ACCENT_TXT = 0xFF4FC3F7.toInt()

private enum class Screen { SEARCHING, PICK, NOT_FOUND, CAMERA, PROCESSING, DONE, ERROR, SETTINGS }
private enum class Rec { READY, RECORDING, PAUSED }

class MainActivity : Activity() {

    // ---- screens ----
    private val screens = mutableMapOf<Screen, View>()
    @Volatile private var current = Screen.SEARCHING
    private var settingsFrom = Screen.CAMERA

    // ---- views we update ----
    private lateinit var searchingDots: TextView
    private lateinit var pickList: LinearLayout
    private lateinit var notFoundText: TextView
    private lateinit var camTitle: TextView
    private lateinit var camGear: IconButton
    private lateinit var camGrid: IconButton
    private lateinit var camRec: IconButton
    private lateinit var camPause: IconButton
    private lateinit var camStop: IconButton
    private lateinit var preview: ImageView
    private lateinit var grid: GridOverlay
    private lateinit var previewHint: TextView
    private lateinit var doneName: TextView
    private lateinit var errorText: TextView
    private lateinit var syncValue: TextView
    private lateinit var manualIp: EditText
    private lateinit var settingsMsg: TextView
    private val stepDots = mutableListOf<View>()
    private val stepTexts = mutableListOf<TextView>()

    // ---- state ----
    private var phoneIp: String? = null
    private var phoneName = ""
    private var syncMs = 0
    private var gridOn = true
    @Volatile private var previewOn = true
    @Volatile private var previewRunning = false
    @Volatile private var resumed = false
    @Volatile private var scanning = false
    @Volatile private var busy = false

    private var rec = Rec.READY
    private var camMsg: String? = null
    private var accumMs = 0L
    private var segStart = 0L
    private var blink = false
    private var dotsPhase = 0

    private var recorder: MediaRecorder? = null
    private val audioFile by lazy { File(cacheDir, "audio.m4a") }
    @Volatile private var audioLeadMs = 0L

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    // ============================ small helpers ============================

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(s: String, sp: Float = 14f, color: Int = C_TEXT, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun pill(label: String, color: Int = C_ACCENT, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(C_TEXT)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        minHeight = dp(40)
        setPadding(dp(18), dp(8), dp(18), dp(8))
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(24).toFloat()
        }
        setOnClickListener { onClick() }
    }

    private fun page() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(14), dp(18), dp(14))
    }

    private fun LinearLayout.put(
        v: View, top: Int = 0, w: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f
    ) {
        addView(v, LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) })
    }

    private fun uiRun(block: () -> Unit) = runOnUiThread(block)

    @Suppress("DEPRECATION")
    private fun buzz(vararg pattern: Long) {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (pattern.size == 1) v.vibrate(pattern[0]) else v.vibrate(pattern, -1)
        } catch (e: Exception) {
            // no vibrator
        }
    }

    private fun mmss(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun friendly(e: Exception): String {
        val m = e.message ?: ""
        return if (e is IOException) "Connection lost\nto phone"
        else m.take(80).ifEmpty { "Something went wrong" }
    }

    private fun shortName(n: String) = n.substringAfter(' ', n).take(12)

    // ============================ build the screens ============================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncMs = prefs.getInt("sync", 0)
        gridOn = prefs.getBoolean("grid", true)
        previewOn = prefs.getBoolean("preview", true)

        val root = FrameLayout(this).apply { setBackgroundColor(C_BG) }

        fun add(s: Screen, v: View) {
            v.visibility = View.GONE
            screens[s] = v
            root.addView(v, FrameLayout.LayoutParams(-1, -1))
        }

        add(Screen.SEARCHING, buildSearching())
        add(Screen.PICK, buildPick())
        add(Screen.NOT_FOUND, buildNotFound())
        add(Screen.CAMERA, buildCamera())
        add(Screen.PROCESSING, buildProcessing())
        add(Screen.DONE, buildDone())
        add(Screen.ERROR, buildError())
        add(Screen.SETTINGS, buildSettings())
        setContentView(root)

        scan()
    }

    // 1. Searching
    private fun buildSearching() = page().apply {
        searchingDots = tv("●  ○  ○", 24f, C_ACCENT_TXT)
        put(searchingDots)
        put(tv("Looking for\nyour phone…", 16f), top = 12)
    }

    // 2a. Pick phone
    private fun buildPick() = ScrollView(this).apply {
        pickList = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        addView(pickList)
    }

    // 2b. Not found
    private fun buildNotFound() = page().apply {
        put(IconButton(this@MainActivity, Icon.WARN, C_AMBER), w = dp(44), h = dp(44))
        put(tv("No phone found", 16f, C_TEXT, true), top = 6)
        notFoundText = tv(NOT_FOUND_TEXT, 13f, C_DIM)
        put(notFoundText, top = 4)
        put(pill("Try again") { scan() }, top = 10)
    }

    // 3-4. Ready / Recording / Paused share one screen
    private fun buildCamera(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }

        camGear = IconButton(this, Icon.GEAR, C_TEXT).apply {
            setOnClickListener { if (rec == Rec.READY && !busy) openSettings(Screen.CAMERA) }
        }
        camGrid = IconButton(this, Icon.GRID, C_TEXT).apply {
            setOnClickListener { setGrid(!gridOn) }
        }
        camTitle = tv("", 15f, C_TEXT, true).apply { setSingleLine() }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            put(camGear, w = dp(30), h = dp(30))
            put(camTitle, w = 0, h = ViewGroup.LayoutParams.WRAP_CONTENT, weight = 1f)
            put(camGrid, w = dp(30), h = dp(30))
        }
        col.put(top, h = dp(36), w = ViewGroup.LayoutParams.MATCH_PARENT)

        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF121212.toInt())
        }
        grid = GridOverlay(this).apply { on = gridOn }
        previewHint = tv("Waiting for camera…", 13f, C_DIM)
        val box = FrameLayout(this).apply {
            addView(preview, FrameLayout.LayoutParams(-1, -1))
            addView(grid, FrameLayout.LayoutParams(-1, -1))
            addView(previewHint, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        col.put(box, top = 2, w = ViewGroup.LayoutParams.MATCH_PARENT, h = 0, weight = 1f)

        camRec = IconButton(this, Icon.REC).apply { setOnClickListener { startRec() } }
        camPause = IconButton(this, Icon.PAUSE, C_TEXT, C_CARD).apply {
            setOnClickListener { if (rec == Rec.PAUSED) resumeRec() else pauseRec() }
        }
        camStop = IconButton(this, Icon.STOP, C_TEXT, C_RED).apply { setOnClickListener { stopRec() } }

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            put(camRec, w = dp(54), h = dp(54))
            put(camPause, w = dp(48), h = dp(48))
            put(camStop, w = dp(48), h = dp(48)).also {
                (camStop.layoutParams as LinearLayout.LayoutParams).leftMargin = dp(18)
            }
        }
        col.put(bottom, top = 4, w = ViewGroup.LayoutParams.MATCH_PARENT, h = dp(58))
        return col
    }

    // 5. Processing
    private fun buildProcessing() = page().apply {
        put(tv("Saving video…", 17f, C_TEXT, true))
        val labels = listOf("Video stopped", "Sound sent", "Adding sound")
        labels.forEach { label ->
            val dot = View(this@MainActivity)
            val t = tv(label, 15f, C_DIM).apply { gravity = Gravity.START }
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                put(dot, w = dp(14), h = dp(14))
                put(t).also { (t.layoutParams as LinearLayout.LayoutParams).leftMargin = dp(10) }
            }
            stepDots += dot
            stepTexts += t
            put(row, top = 12)
        }
        setStep(0, 0); setStep(1, 0); setStep(2, 0)
    }

    private fun setStep(i: Int, state: Int) {   // 0 waiting, 1 working, 2 done
        stepDots[i].background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            when (state) {
                0 -> { setColor(0); setStroke(dp(2), 0xFF5F6368.toInt()) }
                1 -> { setColor(0); setStroke(dp(3), C_ACCENT_TXT) }
                else -> setColor(C_GREEN)
            }
        }
        stepTexts[i].setTextColor(if (state == 0) C_DIM else C_TEXT)
    }

    // 6. Done
    private fun buildDone() = page().apply {
        put(IconButton(this@MainActivity, Icon.CHECK, C_TEXT, C_GREEN), w = dp(52), h = dp(52))
        put(tv("Saved on phone", 17f, C_TEXT, true), top = 8)
        put(tv("Gallery → RemoteCam", 13f, C_DIM), top = 2)
        doneName = tv("", 11f, C_DIM)
        put(doneName, top = 2)
        put(pill("New video") { show(Screen.CAMERA) }, top = 12)
    }

    // 7. Error
    private fun buildError() = page().apply {
        put(IconButton(this@MainActivity, Icon.CROSS, C_TEXT, C_RED), w = dp(46), h = dp(46))
        errorText = tv("", 15f, C_TEXT, true)
        put(errorText, top = 8)
        put(pill("Retry") { scan() }, top = 12)
        put(pill("Settings", C_CARD) { openSettings(Screen.ERROR) }, top = 6)
    }

    // 8. Settings
    private fun buildSettings(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(18))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            put(IconButton(this@MainActivity, Icon.BACK, C_TEXT).apply {
                setOnClickListener { show(settingsFrom) }
            }, w = dp(34), h = dp(34))
            put(tv("Settings", 17f, C_TEXT, true), w = 0, weight = 1f)
        }
        col.put(header, w = ViewGroup.LayoutParams.MATCH_PARENT)

        col.put(tv("Sound sync", 13f, C_DIM), top = 10)
        syncValue = tv("", 17f, C_TEXT, true)
        val syncRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            put(IconButton(this@MainActivity, Icon.MINUS, C_TEXT, C_CARD).apply {
                setOnClickListener { changeSync(-50) }
            }, w = dp(40), h = dp(40))
            put(syncValue, w = dp(96))
            put(IconButton(this@MainActivity, Icon.PLUS, C_TEXT, C_CARD).apply {
                setOnClickListener { changeSync(50) }
            }, w = dp(40), h = dp(40))
        }
        col.put(syncRow, top = 4, w = ViewGroup.LayoutParams.MATCH_PARENT)
        col.put(tv("− sound later   + sound earlier", 11f, C_DIM), top = 2)
        updateSync()

        col.put(toggleRow("Preview", previewOn) { on ->
            previewOn = on
            prefs.edit().putBoolean("preview", on).apply()
            applyPreviewSetting()
        }, top = 14, w = ViewGroup.LayoutParams.MATCH_PARENT)
        col.put(toggleRow("Grid", gridOn) { on -> setGrid(on) }, top = 8, w = ViewGroup.LayoutParams.MATCH_PARENT)

        col.put(pill("Change phone  ›", C_CARD) { scan(forcePick = true) }, top = 14, w = ViewGroup.LayoutParams.MATCH_PARENT)

        col.put(tv("Enter IP manually", 13f, C_DIM), top = 14)
        manualIp = EditText(this).apply {
            hint = "192.168.43.1"
            setHintTextColor(0xFF5F6368.toInt())
            setTextColor(C_TEXT)
            textSize = 15f
            setSingleLine()
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        col.put(manualIp, w = ViewGroup.LayoutParams.MATCH_PARENT)
        settingsMsg = tv("", 12f, C_AMBER)
        col.put(pill("Use this IP", C_CARD) { useManualIp() }, top = 4, w = ViewGroup.LayoutParams.MATCH_PARENT)
        col.put(settingsMsg, top = 4)

        return ScrollView(this).apply { addView(col) }
    }

    private fun toggleRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        var state = initial
        val btn = pill(if (state) "ON" else "OFF", if (state) C_GREEN else C_CARD) {}
        fun paint() {
            btn.text = if (state) "ON" else "OFF"
            (btn.background as GradientDrawable).setColor(if (state) C_GREEN else C_CARD)
        }
        btn.setOnClickListener {
            state = !state
            paint()
            onChange(state)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            put(tv(label, 16f, C_TEXT).apply { gravity = Gravity.START }, w = 0, weight = 1f)
            put(btn, w = dp(80))
        }
    }

    // ============================ showing screens ============================

    private fun show(s: Screen) {
        current = s
        screens.forEach { (k, v) -> v.visibility = if (k == s) View.VISIBLE else View.GONE }

        if (s == Screen.CAMERA) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        when (s) {
            Screen.SEARCHING -> { ui.removeCallbacks(dotsTick); ui.post(dotsTick) }
            Screen.CAMERA -> {
                updateCam()
                applyPreviewSetting()
                ui.removeCallbacks(tick)
                ui.post(tick)
            }
            else -> {}
        }
    }

    private fun showError(msg: String) {
        errorText.text = msg
        show(Screen.ERROR)
    }

    private val dotsTick = object : Runnable {
        override fun run() {
            if (current != Screen.SEARCHING) return
            dotsPhase = (dotsPhase + 1) % 3
            searchingDots.text = (0 until 3).joinToString("  ") { if (it == dotsPhase) "●" else "○" }
            ui.postDelayed(this, 350)
        }
    }

    /** Runs twice a second on the camera screen: timer, blinking pause, preview watchdog. */
    private val tick = object : Runnable {
        override fun run() {
            if (current != Screen.CAMERA) return
            blink = !blink
            updateTitle()
            startPreviewLoop()
            ui.postDelayed(this, 500)
        }
    }

    // ============================ camera screen state ============================

    private fun elapsed(): Long =
        accumMs + if (rec == Rec.RECORDING) SystemClock.elapsedRealtime() - segStart else 0L

    private fun setTitle(dot: Int?, label: String, color: Int) {
        val sb = SpannableStringBuilder()
        if (dot != null) {
            sb.append("● ")
            sb.setSpan(ForegroundColorSpan(dot), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val start = sb.length
        sb.append(label)
        sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        camTitle.text = sb
    }

    private fun updateTitle() {
        camTitle.alpha = 1f
        val msg = camMsg
        when {
            msg != null -> setTitle(null, msg, C_AMBER)
            rec == Rec.READY -> setTitle(C_GREEN, shortName(phoneName), C_TEXT)
            rec == Rec.RECORDING -> setTitle(C_RED, mmss(elapsed()), C_TEXT)
            else -> {
                setTitle(null, "PAUSED ${mmss(elapsed())}", C_AMBER)
                camTitle.alpha = if (blink) 1f else 0.35f
            }
        }
    }

    private fun updateCam() {
        val canPause = Build.VERSION.SDK_INT >= 24
        camRec.visibility = if (rec == Rec.READY) View.VISIBLE else View.GONE
        camPause.visibility = if (rec == Rec.READY || !canPause) View.GONE else View.VISIBLE
        camPause.icon = if (rec == Rec.PAUSED) Icon.PLAY else Icon.PAUSE
        camStop.visibility = if (rec == Rec.READY) View.GONE else View.VISIBLE
        camGear.alpha = if (rec == Rec.READY) 1f else 0.25f
        camGrid.alpha = if (gridOn) 1f else 0.45f
        updateTitle()
    }

    private fun setGrid(on: Boolean) {
        gridOn = on
        prefs.edit().putBoolean("grid", on).apply()
        grid.on = on
        camGrid.alpha = if (on) 1f else 0.45f
    }

    private fun applyPreviewSetting() {
        if (previewOn) {
            previewHint.text = "Waiting for camera…"
            previewHint.visibility = if (preview.drawable == null) View.VISIBLE else View.GONE
            startPreviewLoop()
        } else {
            preview.setImageDrawable(null)
            previewHint.text = "Preview off"
            previewHint.visibility = View.VISIBLE
        }
    }

    private fun changeSync(delta: Int) {
        syncMs += delta
        prefs.edit().putInt("sync", syncMs).apply()
        updateSync()
    }

    private fun updateSync() {
        syncValue.text = (if (syncMs > 0) "+" else "") + "$syncMs ms"
    }

    private fun openSettings(from: Screen) {
        settingsFrom = from
        settingsMsg.text = ""
        show(Screen.SETTINGS)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (current == Screen.CAMERA) {
            updateCam()
            ui.removeCallbacks(tick)
            ui.post(tick)
        }
        startPreviewLoop()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        when {
            current == Screen.SETTINGS -> show(settingsFrom)
            rec != Rec.READY || busy -> {}      // do not leave while recording
            else -> super.onBackPressed()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            camMsg = "Mic allowed. Tap REC"
        } else {
            camMsg = "Mic not allowed"
        }
        if (current == Screen.CAMERA) updateTitle()
    }

    // ============================ finding the phone ============================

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

    private fun get(ip: String, path: String, connectMs: Int = 3000, readMs: Int = 5000): String {
        val c = URL("http://$ip:$PORT$path").openConnection() as HttpURLConnection
        c.connectTimeout = connectMs
        c.readTimeout = readMs
        try {
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** Returns the phone's name if a RemoteCam phone answers at this address. */
    private fun probe(ip: String, connectMs: Int, readMs: Int): String? = try {
        val t = get(ip, "/name", connectMs, readMs)
        if (t.startsWith("RemoteCam:")) t.removePrefix("RemoteCam:") else null
    } catch (e: Exception) {
        null
    }

    private fun scan(forcePick: Boolean = false) {
        if (scanning) return
        val base = localBase()
        if (base == null) {
            notFoundText.text = "Not on Wi-Fi.\nConnect the watch to\nyour phone's hotspot."
            show(Screen.NOT_FOUND)
            return
        }
        notFoundText.text = NOT_FOUND_TEXT
        scanning = true
        show(Screen.SEARCHING)

        Thread {
            val saved = prefs.getString("ip", null)
            if (!forcePick && saved != null && saved.startsWith("$base.")) {
                val n = probe(saved, 900, 900)
                if (n != null) {
                    scanning = false
                    uiRun { select(saved, n) }
                    return@Thread
                }
            }

            val found = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
            val pool = Executors.newFixedThreadPool(64)
            for (i in 1..254) {
                val ip = "$base.$i"
                pool.execute {
                    val n = probe(ip, 500, 800)
                    if (n != null) found.add(ip to n)
                }
            }
            pool.shutdown()
            pool.awaitTermination(30, TimeUnit.SECONDS)

            val list = found.toList().sortedBy { it.first }
            uiRun {
                scanning = false
                if (list.isEmpty()) {
                    show(Screen.NOT_FOUND)
                } else {
                    val pick = if (forcePick) null
                    else list.firstOrNull { it.first == saved } ?: list.singleOrNull()
                    if (pick != null) select(pick.first, pick.second) else showPick(list)
                }
            }
        }.start()
    }

    private fun showPick(list: List<Pair<String, String>>) {
        pickList.removeAllViews()
        pickList.put(tv("Choose phone", 17f, C_TEXT, true))
        list.forEach { (ip, name) ->
            pickList.put(
                pill("$name\n$ip", C_CARD) { select(ip, name) },
                top = 8, w = ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        show(Screen.PICK)
    }

    private fun select(ip: String, name: String) {
        phoneIp = ip
        phoneName = name
        prefs.edit().putString("ip", ip).apply()
        rec = Rec.READY
        camMsg = null
        preview.setImageDrawable(null)
        show(Screen.CAMERA)
    }

    private fun useManualIp() {
        val ip = manualIp.text.toString().trim()
        if (ip.isEmpty()) return
        settingsMsg.text = "Checking…"
        Thread {
            val n = probe(ip, 1500, 1500)
            uiRun {
                if (n != null) select(ip, n) else settingsMsg.text = "No RemoteCam at $ip"
            }
        }.start()
    }

    // ============================ live preview ============================

    private fun startPreviewLoop() {
        val ip = phoneIp ?: return
        synchronized(this) {
            if (previewRunning || !previewOn || !resumed || current != Screen.CAMERA) return
            previewRunning = true
        }
        Thread {
            var fails = 0
            while (previewOn && resumed && phoneIp == ip && current == Screen.CAMERA && !isFinishing) {
                try {
                    val c = URL("http://$ip:$PORT/preview").openConnection() as HttpURLConnection
                    c.connectTimeout = 1500
                    c.readTimeout = 1500
                    if (c.responseCode == 200) {
                        val bytes = c.inputStream.readBytes()
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) uiRun {
                            preview.setImageBitmap(bmp)
                            grid.setImageSize(bmp.width, bmp.height)
                            previewHint.visibility = View.GONE
                        }
                    }
                    c.disconnect()
                    fails = 0
                } catch (e: Exception) {
                    fails++
                    // lost the phone while only framing the shot
                    if (fails >= 15 && rec == Rec.READY && !busy) {
                        uiRun {
                            if (current == Screen.CAMERA && rec == Rec.READY && !busy) {
                                showError("Connection lost\nto phone")
                            }
                        }
                        break
                    }
                }
                try { Thread.sleep(120) } catch (e: InterruptedException) { break }
            }
            previewRunning = false
        }.start()
    }

    // ============================ recording ============================

    @Suppress("DEPRECATION")
    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()

    private fun stopAudio() {
        val r = recorder ?: return
        recorder = null
        try { r.stop() } catch (e: Exception) {}
        try { r.release() } catch (e: Exception) {}
    }

    private fun keepAlive(on: Boolean) {
        val i = Intent(this, KeepAliveService::class.java)
        if (on) {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        } else {
            stopService(i)
        }
    }

    private fun startRec() {
        val ip = phoneIp ?: return
        if (busy || rec != Rec.READY) return

        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            camMsg = "Allow the mic…"
            updateTitle()
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }

        try {
            keepAlive(true)
            val r = newRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44100)
            r.setAudioEncodingBitRate(96000)
            r.setOutputFile(audioFile.absolutePath)
            r.prepare()
            r.start()
            recorder = r
        } catch (e: Exception) {
            stopAudio()
            keepAlive(false)
            showError("Microphone error")
            return
        }

        busy = true
        val t0 = SystemClock.elapsedRealtime()
        camMsg = "Starting camera…"
        updateTitle()

        Thread {
            try {
                val tSend = SystemClock.elapsedRealtime()
                get(ip, "/start")
                val rtt = SystemClock.elapsedRealtime() - tSend
                audioLeadMs = (tSend - t0) + rtt / 2

                val st = waitStatus(ip, 8000) { it.startsWith("recording") || it.startsWith("error") }
                if (st == null || !st.startsWith("recording")) throw IllegalStateException(st ?: "Camera did not start")

                uiRun {
                    rec = Rec.RECORDING
                    accumMs = 0L
                    segStart = SystemClock.elapsedRealtime()
                    camMsg = null
                    busy = false
                    buzz(80)
                    updateCam()
                }
            } catch (e: Exception) {
                uiRun { abortRecording(friendly(e)) }
            }
        }.start()
    }

    /** Something went wrong in the middle of a recording: clean up and show the error screen. */
    private fun abortRecording(msg: String) {
        val ip = phoneIp
        stopAudio()
        keepAlive(false)
        rec = Rec.READY
        accumMs = 0L
        camMsg = null
        busy = false
        if (ip != null) Thread { try { get(ip, "/stop") } catch (e: Exception) {} }.start()
        showError(msg)
    }

    private fun pauseRec() {
        val ip = phoneIp ?: return
        if (rec != Rec.RECORDING || busy) return
        // stop the microphone first, then tell the phone
        try { if (Build.VERSION.SDK_INT >= 24) recorder?.pause() } catch (e: Exception) {}
        accumMs += SystemClock.elapsedRealtime() - segStart
        rec = Rec.PAUSED
        buzz(60)
        updateCam()
        Thread {
            try { get(ip, "/pause") } catch (e: Exception) { uiRun { abortRecording(friendly(e)) } }
        }.start()
    }

    private fun resumeRec() {
        val ip = phoneIp ?: return
        if (rec != Rec.PAUSED || busy) return
        busy = true
        Thread {
            try {
                get(ip, "/resume")      // phone first, the microphone follows at once
                uiRun {
                    try { if (Build.VERSION.SDK_INT >= 24) recorder?.resume() } catch (e: Exception) {}
                    segStart = SystemClock.elapsedRealtime()
                    rec = Rec.RECORDING
                    busy = false
                    buzz(0, 60, 80, 60)
                    updateCam()
                }
            } catch (e: Exception) {
                uiRun { abortRecording(friendly(e)) }
            }
        }.start()
    }

    private fun stopRec() {
        val ip = phoneIp ?: return
        if (rec == Rec.READY || busy) return
        busy = true

        stopAudio() // microphone and video stop at the same moment (works while paused too)
        rec = Rec.READY
        accumMs = 0L
        camMsg = null
        setStep(0, 1); setStep(1, 0); setStep(2, 0)
        show(Screen.PROCESSING)

        Thread {
            try {
                get(ip, "/stop")
                var st: String? = waitStatus(ip, 20000) { it == "stopped" || it.startsWith("error") }
                if (st == null || st.startsWith("error")) throw IllegalStateException(st ?: "Video was not saved")
                uiRun { setStep(0, 2); setStep(1, 1) }

                val reply = uploadAudio(ip, audioFile, audioLeadMs + syncMs)
                if (reply.startsWith("error")) throw IllegalStateException(reply)
                uiRun { setStep(1, 2); setStep(2, 1) }

                st = waitStatus(ip, 120000) { it.startsWith("ready") || it.startsWith("error") }
                if (st == null || !st.startsWith("ready")) throw IllegalStateException(st ?: "Merge timed out")
                val name = st.removePrefix("ready: ")

                audioFile.delete()      // the watch keeps nothing
                uiRun {
                    setStep(2, 2)
                    doneName.text = name
                    buzz(0, 70, 90, 70)
                    show(Screen.DONE)
                }
            } catch (e: Exception) {
                uiRun { showError(friendly(e)) }
            } finally {
                busy = false
                uiRun { keepAlive(false) }
            }
        }.start()
    }

    private fun waitStatus(ip: String, timeoutMs: Long, done: (String) -> Boolean): String? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            try {
                val s = get(ip, "/status")
                if (done(s)) return s
            } catch (e: Exception) {
                // try again
            }
            Thread.sleep(400)
        }
        return null
    }

    private fun uploadAudio(ip: String, file: File, leadMs: Long): String {
        val c = URL("http://$ip:$PORT/audio").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setFixedLengthStreamingMode(file.length())
        c.setRequestProperty("X-Lead-Ms", leadMs.toString())
        c.connectTimeout = 5000
        c.readTimeout = 60000
        try {
            file.inputStream().use { i -> c.outputStream.use { o -> i.copyTo(o) } }
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    companion object {
        private const val NOT_FOUND_TEXT = "Turn on hotspot and\nopen RemoteCam\non the phone."
    }
}
