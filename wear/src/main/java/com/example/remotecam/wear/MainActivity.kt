package com.example.remotecam.wear

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Vibrator
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

const val PORT = 8080

enum class S { SEARCH, PICK, NOTFOUND, READY, RECORDING, PAUSED, PROCESSING, DONE, ERROR, SETTINGS }

class MainActivity : Activity() {

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private var state = S.SEARCH
    private var prevState = S.READY

    private lateinit var root: FrameLayout
    private lateinit var previewBox: FrameLayout
    private lateinit var previewImg: ImageView
    private lateinit var previewHint: TextView
    private lateinit var gridOverlay: GridOverlay

    private var phoneIp: String? = null
    private var phoneName = ""
    private var foundPhones = listOf<Pair<String, String>>()
    private var notFoundMsg = ""
    private var errorMsg = ""
    private var procStep = 0

    private var syncMs = 0
    private var previewOn = true
    private var gridOn = true

    @Volatile private var scanning = false
    @Volatile private var previewRunning = false
    @Volatile private var resumed = false
    @Volatile private var busy = false
    @Volatile private var switching = false
    @Volatile private var gotFrame = false

    private var recorder: MediaRecorder? = null
    private val audioFile by lazy { File(cacheDir, "audio.m4a") }
    @Volatile private var audioLeadMs = 0L
    private var recConfirmed = false
    private var recAccumMs = 0L
    private var recSeg = 0L
    private var recTimerView: TextView? = null

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    // ================================================================ setup

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncMs = prefs.getInt("sync", 0)
        previewOn = prefs.getBoolean("preview", true)
        gridOn = prefs.getBoolean("grid", true)

        previewImg = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        gridOverlay = GridOverlay(this).apply { show = gridOn }
        previewHint = tv("Starting camera…", 14f, 0xFF999999.toInt())
        previewBox = FrameLayout(this).apply {
            setBackgroundColor(0xFF111111.toInt())
            addView(previewImg, MATCH, MATCH)
            addView(gridOverlay, MATCH, MATCH)
            addView(previewHint, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }

        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        scan()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        startPreviewLoop()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (state) {
            S.RECORDING, S.PAUSED, S.PROCESSING -> moveTaskToBack(true) // keep recording
            S.SETTINGS -> closeSettings()
            else -> super.onBackPressed()
        }
    }

    // ================================================================ view helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(s: String, size: Float = 16f, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(14), dp(14), dp(14))
    }

    private fun lp(w: Int, h: Int, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) }

    private fun fmt(ms: Long): String {
        val s = ms / 1000
        return "%02d:%02d".format(s / 60, s % 60)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    @Suppress("DEPRECATION")
    private fun vibrate(vararg ms: Long) {
        try {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            if (!v.hasVibrator()) return
            v.vibrate(longArrayOf(0) + ms, -1)
        } catch (e: Exception) {
            // no vibrator
        }
    }

    // ================================================================ state + rendering

    private fun go(s: S) {
        runOnUiThread {
            state = s
            render()
        }
    }

    private fun fail(msg: String) {
        errorMsg = msg
        go(S.ERROR)
    }

    private fun previewStates() = state == S.READY || state == S.RECORDING || state == S.PAUSED

    private fun render() {
        (previewBox.parent as? ViewGroup)?.removeView(previewBox)
        root.removeAllViews()
        recTimerView = null

        val screen: View = when (state) {
            S.SEARCH -> screenSearch()
            S.PICK -> screenPick()
            S.NOTFOUND -> screenNotFound()
            S.READY -> screenReady()
            S.RECORDING -> screenRecording()
            S.PAUSED -> screenPaused()
            S.PROCESSING -> screenProcessing()
            S.DONE -> screenDone()
            S.ERROR -> screenError()
            S.SETTINGS -> screenSettings()
        }
        root.addView(screen, FrameLayout.LayoutParams(MATCH, MATCH))

        if (previewStates() && previewOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewHint.text = if (!previewOn) "Preview off" else "Starting camera…"
        previewHint.visibility = if (gotFrame && previewOn) View.GONE else View.VISIBLE
        if (previewStates()) startPreviewLoop()
    }

    private fun topBar(left: View?, center: View, right: View?): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(left ?: View(this@MainActivity), LinearLayout.LayoutParams(dp(36), dp(36)))
            addView(center, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(right ?: View(this@MainActivity), LinearLayout.LayoutParams(dp(36), dp(36)))
        }

    private fun iconBtn(kind: Int, bg: Int, size: Int, onClick: () -> Unit) =
        IconButton(this, kind, bg).apply { setOnClickListener { onClick() } }.also { it.minimumWidth = dp(size) }

    private fun controls(vararg buttons: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        buttons.forEach {
            addView(it, LinearLayout.LayoutParams(dp(60), dp(60)).apply {
                leftMargin = dp(12); rightMargin = dp(12)
            })
        }
    }

    private fun previewScreen(top: View, bottom: View): View = column().apply {
        gravity = Gravity.TOP
        setPadding(dp(8), dp(8), dp(8), dp(8))
        addView(top, lp(MATCH, WRAP))
        addView(previewBox, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { topMargin = dp(4); bottomMargin = dp(6) })
        addView(bottom, lp(MATCH, WRAP))
    }

    // ---------------------------------------------------------------- screens

    private fun screenSearch(): View = column().apply {
        addView(ProgressBar(this@MainActivity))
        addView(tv("Looking for your phone…", 16f), lp(WRAP, WRAP, 12))
    }

    private fun screenPick(): View {
        val list = column().apply { gravity = Gravity.TOP }
        list.addView(tv("Choose phone", 18f, Color.WHITE, true), lp(MATCH, WRAP))
        foundPhones.forEach { (ip, name) ->
            list.addView(btn("$name\n$ip") { select(ip, name) }, lp(MATCH, WRAP, 8))
        }
        return ScrollView(this).apply { addView(list) }
    }

    private fun screenNotFound(): View = column().apply {
        addView(tv("No phone found", 18f, Color.WHITE, true))
        addView(tv(notFoundMsg, 14f, 0xFFBBBBBB.toInt()), lp(MATCH, WRAP, 8))
        addView(btn("Try again") { scan() }, lp(MATCH, WRAP, 12))
        addView(btn("Settings") { openSettings() }, lp(MATCH, WRAP, 4))
    }

    private fun readyTitle(): TextView {
        val sp = SpannableString("$phoneName ●")
        sp.setSpan(ForegroundColorSpan(0xFF4CAF50.toInt()), sp.length - 1, sp.length, 0)
        return TextView(this).apply {
            text = sp
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
    }

    private fun gridButton() = IconButton(this, IconButton.GRID, 0).apply { setOnClickListener { toggleGrid() } }

    private fun screenReady(): View {
        val gear = IconButton(this, IconButton.GEAR, 0).apply { setOnClickListener { openSettings() } }
        val rec = IconButton(this, IconButton.REC, 0xFFE53935.toInt()).apply { setOnClickListener { startRec() } }
        return previewScreen(topBar(gear, readyTitle(), gridButton()), controls(rec))
    }

    private fun screenRecording(): View {
        val timer = tv("Starting…", 18f, 0xFFFF5252.toInt(), true)
        recTimerView = timer
        ui.removeCallbacks(tick)
        ui.post(tick)

        val stop = IconButton(this, IconButton.STOP, 0xFFE53935.toInt()).apply { setOnClickListener { stopRec() } }
        val bottom = if (Build.VERSION.SDK_INT >= 24) {
            val pause = IconButton(this, IconButton.PAUSE, 0xFF616161.toInt()).apply { setOnClickListener { pauseRec() } }
            controls(pause, stop)
        } else controls(stop)
        return previewScreen(topBar(null, timer, gridButton()), bottom)
    }

    private fun screenPaused(): View {
        val timer = tv("PAUSED ${fmt(recAccumMs)}", 18f, 0xFFFFB300.toInt(), true)
        val resume = IconButton(this, IconButton.PLAY, 0xFF43A047.toInt()).apply { setOnClickListener { resumeRec() } }
        val stop = IconButton(this, IconButton.STOP, 0xFFE53935.toInt()).apply { setOnClickListener { stopRec() } }
        return previewScreen(topBar(null, timer, gridButton()), controls(resume, stop))
    }

    private fun screenProcessing(): View {
        val labels = listOf("Video stopped", "Sound sent", "Adding sound")
        return column().apply {
            addView(tv("Saving video…", 18f, Color.WHITE, true))
            labels.forEachIndexed { i, label ->
                val (mark, color) = when {
                    i < procStep -> "✓" to 0xFF4CAF50.toInt()
                    i == procStep -> "…" to Color.WHITE
                    else -> "○" to 0xFF777777.toInt()
                }
                addView(tv("$mark $label", 15f, color).apply { gravity = Gravity.START }, lp(WRAP, WRAP, 10))
            }
        }
    }

    private fun screenDone(): View = column().apply {
        addView(tv("✓", 40f, 0xFF4CAF50.toInt(), true))
        addView(tv("Saved on phone", 18f, Color.WHITE, true), lp(WRAP, WRAP, 4))
        addView(tv("Gallery → RemoteCam", 14f, 0xFFBBBBBB.toInt()), lp(WRAP, WRAP, 4))
        addView(btn("New video") { newVideo() }, lp(MATCH, WRAP, 14))
    }

    private fun screenError(): View = column().apply {
        addView(tv("Something went wrong", 18f, 0xFFFF5252.toInt(), true))
        addView(tv(errorMsg, 14f, 0xFFBBBBBB.toInt()), lp(MATCH, WRAP, 8))
        addView(btn("Retry") { retry() }, lp(MATCH, WRAP, 12))
        addView(btn("Settings") { openSettings() }, lp(MATCH, WRAP, 4))
    }

    private fun screenSettings(): View {
        val c = column().apply { gravity = Gravity.TOP }
        c.addView(btn("‹ Back") { closeSettings() }, lp(MATCH, WRAP))

        // sound sync
        val syncLabel = tv("Sound sync: $syncMs ms", 15f, Color.WHITE, true)
        c.addView(syncLabel, lp(MATCH, WRAP, 12))
        c.addView(tv("Sound heard too late? Tap Earlier.", 12f, 0xFF999999.toInt()), lp(MATCH, WRAP))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(btn("Later −50") { changeSync(-50); syncLabel.text = "Sound sync: $syncMs ms" }, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(btn("Earlier +50") { changeSync(50); syncLabel.text = "Sound sync: $syncMs ms" }, LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        c.addView(row, lp(MATCH, WRAP, 4))

        // toggles
        val previewBtn = Button(this)
        val gridBtn = Button(this)
        previewBtn.text = "Preview: " + if (previewOn) "ON" else "OFF"
        gridBtn.text = "Grid: " + if (gridOn) "ON" else "OFF"
        previewBtn.setOnClickListener {
            previewOn = !previewOn
            prefs.edit().putBoolean("preview", previewOn).apply()
            gotFrame = false
            previewImg.setImageDrawable(null)
            previewBtn.text = "Preview: " + if (previewOn) "ON" else "OFF"
        }
        gridBtn.setOnClickListener {
            toggleGrid()
            gridBtn.text = "Grid: " + if (gridOn) "ON" else "OFF"
        }
        c.addView(previewBtn, lp(MATCH, WRAP, 12))
        c.addView(gridBtn, lp(MATCH, WRAP, 4))

        c.addView(btn("Change phone") { scan() }, lp(MATCH, WRAP, 12))

        val manual = EditText(this).apply {
            hint = "Phone IP, e.g. 192.168.43.1"
            setSingleLine()
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(0xFF777777.toInt())
        }
        c.addView(manual, lp(MATCH, WRAP, 8))
        c.addView(btn("Use this IP") { selectManual(manual.text.toString().trim()) }, lp(MATCH, WRAP))

        return ScrollView(this).apply { addView(c) }
    }

    // ================================================================ settings / small actions

    private fun openSettings() {
        if (state != S.SETTINGS) prevState = state
        go(S.SETTINGS)
    }

    private fun closeSettings() {
        go(if (prevState == S.SETTINGS) S.READY else prevState)
    }

    private fun changeSync(delta: Int) {
        syncMs += delta
        prefs.edit().putInt("sync", syncMs).apply()
    }

    private fun toggleGrid() {
        gridOn = !gridOn
        prefs.edit().putBoolean("grid", gridOn).apply()
        gridOverlay.show = gridOn
        gridOverlay.invalidate()
    }

    private fun newVideo() {
        gotFrame = false
        previewImg.setImageDrawable(null)
        go(S.READY)
    }

    private fun retry() {
        val ip = phoneIp
        if (ip == null) { scan(); return }
        go(S.SEARCH)
        Thread {
            val ok = try { get(ip, "/ping") == "pong" } catch (e: Exception) { false }
            runOnUiThread { if (ok) newVideo() else scan() }
        }.start()
    }

    // ================================================================ finding the phone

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
        if (scanning || busy) return
        val base = localBase()
        if (base == null) {
            notFoundMsg = "This watch is not on Wi-Fi. Connect it to your phone's hotspot first."
            go(S.NOTFOUND)
            return
        }
        scanning = true
        go(S.SEARCH)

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
                        if (text.startsWith("RemoteCam:")) found.add(ip to text.removePrefix("RemoteCam:"))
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
                    notFoundMsg = "Turn on the phone hotspot, connect this watch to it, and open RemoteCam on the phone."
                    go(S.NOTFOUND)
                } else {
                    val saved = prefs.getString("ip", null)
                    val pick = found.firstOrNull { it.first == saved } ?: found.singleOrNull()
                    if (pick != null) {
                        select(pick.first, pick.second)
                    } else {
                        foundPhones = found.toList()
                        go(S.PICK)
                    }
                }
            }
        }.start()
    }

    private fun select(ip: String, name: String) {
        phoneIp = ip
        phoneName = name
        prefs.edit().putString("ip", ip).apply()
        gotFrame = false
        previewImg.setImageDrawable(null)
        go(S.READY)
    }

    private fun selectManual(ip: String) {
        if (ip.isEmpty()) return
        Thread {
            try {
                val t = get(ip, "/name")
                if (t.startsWith("RemoteCam:")) runOnUiThread { select(ip, t.removePrefix("RemoteCam:")) }
                else runOnUiThread { toast("That is not a RemoteCam phone") }
            } catch (e: Exception) {
                runOnUiThread { toast("Cannot reach $ip") }
            }
        }.start()
    }

    // ================================================================ HTTP helpers

    private fun get(ip: String, path: String): String {
        val c = URL("http://$ip:$PORT$path").openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 5000
        val text = c.inputStream.bufferedReader().readText()
        c.disconnect()
        return text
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
        file.inputStream().use { i -> c.outputStream.use { o -> i.copyTo(o) } }
        val reply = c.inputStream.bufferedReader().readText()
        c.disconnect()
        return reply
    }

    // ================================================================ live preview

    private fun previewActive() = previewOn && resumed && previewStates()

    private fun startPreviewLoop() {
        val ip = phoneIp ?: return
        if (previewRunning || !previewActive()) return
        previewRunning = true
        Thread {
            while (previewActive() && phoneIp == ip && !isFinishing) {
                try {
                    val c = URL("http://$ip:$PORT/preview").openConnection() as HttpURLConnection
                    c.connectTimeout = 1500
                    c.readTimeout = 1500
                    if (c.responseCode == 200) {
                        val bytes = c.inputStream.readBytes()
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            runOnUiThread {
                                previewImg.setImageBitmap(bmp)
                                gridOverlay.aspect = bmp.width.toFloat() / bmp.height
                                gridOverlay.invalidate()
                                gotFrame = true
                                previewHint.visibility = View.GONE
                            }
                        }
                    }
                    c.disconnect()
                } catch (e: Exception) {
                    // skip frame
                }
                Thread.sleep(120)
            }
            previewRunning = false
            if (previewActive()) runOnUiThread { startPreviewLoop() }
        }.start()
    }

    // ================================================================ recording

    private val tick = object : Runnable {
        override fun run() {
            if (state == S.RECORDING) {
                recTimerView?.text = if (!recConfirmed) "Starting…" else "● ${fmt(elapsed())}"
                ui.postDelayed(this, 500)
            }
        }
    }

    private fun elapsed(): Long =
        recAccumMs + if (state == S.RECORDING && recConfirmed) SystemClock.elapsedRealtime() - recSeg else 0L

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
        if (busy || switching || recorder != null) return

        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            toast("Allow the microphone, then tap REC again")
            return
        }

        try {
            audioFile.delete()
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
            fail("Microphone error: ${e.message}")
            return
        }

        val t0 = SystemClock.elapsedRealtime()
        recConfirmed = false
        recAccumMs = 0L
        vibrate(60)
        go(S.RECORDING)

        Thread {
            try {
                val tSend = SystemClock.elapsedRealtime()
                get(ip, "/start")
                val rtt = SystemClock.elapsedRealtime() - tSend
                audioLeadMs = (tSend - t0) + rtt / 2

                val st = waitStatus(ip, 8000) { it.startsWith("recording") || it.startsWith("error") }
                if (st == null || !st.startsWith("recording")) throw Exception(st ?: "camera did not start")
                runOnUiThread {
                    recAccumMs = 0L
                    recSeg = SystemClock.elapsedRealtime()
                    recConfirmed = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    stopAudio()
                    keepAlive(false)
                    fail(e.message ?: "could not start")
                }
            }
        }.start()
    }

    private fun pauseRec() {
        val ip = phoneIp ?: return
        if (state != S.RECORDING || !recConfirmed || busy || switching) return
        switching = true
        Thread {
            try {
                get(ip, "/pause")
                if (Build.VERSION.SDK_INT >= 24) try { recorder?.pause() } catch (e: Exception) {}
                runOnUiThread {
                    recAccumMs += SystemClock.elapsedRealtime() - recSeg
                    vibrate(50)
                    go(S.PAUSED)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Pause failed: ${e.message}") }
            } finally {
                switching = false
            }
        }.start()
    }

    private fun resumeRec() {
        val ip = phoneIp ?: return
        if (state != S.PAUSED || busy || switching) return
        switching = true
        Thread {
            try {
                get(ip, "/resume")
                if (Build.VERSION.SDK_INT >= 24) try { recorder?.resume() } catch (e: Exception) {}
                runOnUiThread {
                    recSeg = SystemClock.elapsedRealtime()
                    vibrate(50, 80, 50)
                    go(S.RECORDING)
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Resume failed: ${e.message}") }
            } finally {
                switching = false
            }
        }.start()
    }

    private fun setStep(n: Int) {
        procStep = n
        runOnUiThread { if (state == S.PROCESSING) render() }
    }

    private fun stopRec() {
        val ip = phoneIp ?: return
        if ((state != S.RECORDING && state != S.PAUSED) || !recConfirmed || busy || switching) return
        busy = true

        stopAudio() // stop the microphone at the same moment as the video
        ui.removeCallbacks(tick)
        vibrate(150)
        procStep = 0
        go(S.PROCESSING)

        Thread {
            try {
                get(ip, "/stop")
                var st: String? = waitStatus(ip, 20000) { it == "stopped" || it.startsWith("error") }
                if (st == null || st.startsWith("error")) throw Exception(st ?: "video was not saved")

                setStep(1)
                val reply = uploadAudio(ip, audioFile, audioLeadMs + syncMs)
                if (reply.startsWith("error")) throw Exception(reply)

                setStep(2)
                st = waitStatus(ip, 120000) { it.startsWith("ready") || it.startsWith("error") }
                if (st == null || !st.startsWith("ready")) throw Exception(st ?: "merge timed out")

                setStep(3)
                audioFile.delete()
                vibrate(80, 100, 80)
                go(S.DONE)
            } catch (e: Exception) {
                fail(e.message ?: "unknown error")
            } finally {
                busy = false
                runOnUiThread { keepAlive(false) }
            }
        }.start()
    }
}
