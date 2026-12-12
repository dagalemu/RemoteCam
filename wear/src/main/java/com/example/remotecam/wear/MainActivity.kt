package com.example.remotecam.wear

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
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
    private lateinit var preview: ImageView
    private lateinit var previewBtn: Button
    private lateinit var syncLabel: TextView

    private var phoneIp: String? = null
    private var syncMs = 0
    @Volatile private var scanning = false
    @Volatile private var previewOn = true
    @Volatile private var previewRunning = false
    @Volatile private var resumed = false
    @Volatile private var busy = false

    private var recorder: MediaRecorder? = null
    private val audioFile by lazy { File(cacheDir, "audio.m4a") }
    @Volatile private var audioLeadMs = 0L
    private var recStart = 0L
    private var lastSavedUri: Uri? = null

    private val ui = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    private val tick = object : Runnable {
        override fun run() {
            if (recorder != null) {
                val s = (SystemClock.elapsedRealtime() - recStart) / 1000
                status.text = "🔴 recording ${s}s"
                ui.postDelayed(this, 1000)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncMs = prefs.getInt("sync", 0)

        selected = TextView(this).apply { text = "No phone selected"; textSize = 14f; gravity = Gravity.CENTER }
        status = TextView(this).apply { text = ""; textSize = 14f; gravity = Gravity.CENTER }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        manual = EditText(this).apply { hint = "Manual IP (if scan fails)"; setSingleLine(); textSize = 13f }
        syncLabel = TextView(this).apply { textSize = 13f; gravity = Gravity.CENTER }
        preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF202020.toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 320)
        }

        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { action() }
        }

        previewBtn = btn("Preview: ON") {
            previewOn = !previewOn
            previewBtn.text = if (previewOn) "Preview: ON" else "Preview: OFF"
            if (previewOn) startPreviewLoop() else preview.setImageDrawable(null)
        }

        updateSyncLabel()
        val syncRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val lp = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }
            addView(btn("Later -50") { changeSync(-50) }, lp())
            addView(btn("Earlier +50") { changeSync(50) }, lp())
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 24, 24, 24)
            addView(selected)
            addView(btn("Find phone") { scan() })
            addView(list)
            addView(preview)
            addView(previewBtn)
            addView(status)
            addView(btn("START REC") { startRec() })
            addView(btn("STOP REC") { stopRec() })
            addView(btn("Play last video") { playLast() })
            addView(syncLabel)
            addView(syncRow)
            addView(manual)
            addView(btn("Use this IP") {
                val ip = manual.text.toString().trim()
                if (ip.isNotEmpty()) select(ip, "Manual")
            })
        }
        setContentView(ScrollView(this).apply { addView(column) })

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

    private fun post(text: String) = runOnUiThread { status.text = text }

    private fun changeSync(delta: Int) {
        syncMs += delta
        prefs.edit().putInt("sync", syncMs).apply()
        updateSyncLabel()
    }

    private fun updateSyncLabel() {
        syncLabel.text = "Sound sync: $syncMs ms"
    }

    // ============================ Finding the phone ============================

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
                    val saved = prefs.getString("ip", null)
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
        prefs.edit().putString("ip", ip).apply()
        selected.text = "Phone: $name\n($ip)"
        status.text = "Ready ✅"
        startPreviewLoop()
    }

    // ============================ HTTP helpers ============================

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

    /** Downloads the finished video from the phone and saves it on the watch. */
    private fun download(ip: String, name: String, progress: (Int) -> Unit): String {
        val c = URL("http://$ip:$PORT/video").openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 60000
        val total = c.contentLength.toLong()

        var location: String
        val out: OutputStream
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/RemoteCam")
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("cannot create file on watch")
            lastSavedUri = uri
            out = contentResolver.openOutputStream(uri) ?: throw IllegalStateException("cannot open file")
            location = "Movies/RemoteCam/$name"
        } else {
            val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: filesDir
            dir.mkdirs()
            val f = File(dir, name)
            out = FileOutputStream(f)
            location = f.absolutePath
            lastSavedUri = null
        }

        out.use { o ->
            c.inputStream.use { i ->
                val buf = ByteArray(32768)
                var done = 0L
                var lastPct = -1
                while (true) {
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct) { lastPct = pct; progress(pct) }
                    }
                }
            }
        }
        c.disconnect()
        return location
    }

    // ============================ Live preview ============================

    private fun startPreviewLoop() {
        val ip = phoneIp ?: return
        if (previewRunning || !previewOn || !resumed) return
        previewRunning = true
        Thread {
            while (previewOn && resumed && phoneIp == ip && !isFinishing) {
                try {
                    val c = URL("http://$ip:$PORT/preview").openConnection() as HttpURLConnection
                    c.connectTimeout = 1500
                    c.readTimeout = 1500
                    if (c.responseCode == 200) {
                        val bytes = c.inputStream.readBytes()
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) runOnUiThread { preview.setImageBitmap(bmp) }
                    }
                    c.disconnect()
                } catch (e: Exception) {
                    // skip frame
                }
                Thread.sleep(120)
            }
            previewRunning = false
        }.start()
    }

    // ============================ Recording ============================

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
        val ip = phoneIp
        if (ip == null) { status.text = "Pick a phone first (Find phone)"; return }
        if (busy || recorder != null) return

        if (Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            status.text = "Allow the microphone, then tap START REC again"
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
            status.text = "❌ Microphone error: ${e.message}"
            return
        }

        val t0 = SystemClock.elapsedRealtime()
        recStart = t0
        status.text = "Starting camera..."

        Thread {
            try {
                val tSend = SystemClock.elapsedRealtime()
                get(ip, "/start")
                val rtt = SystemClock.elapsedRealtime() - tSend
                audioLeadMs = (tSend - t0) + rtt / 2

                val st = waitStatus(ip, 8000) { it.startsWith("recording") || it.startsWith("error") }
                if (st == null || !st.startsWith("recording")) throw Exception(st ?: "camera did not start")
                recStart = SystemClock.elapsedRealtime() - 1000
                runOnUiThread { ui.post(tick) }
            } catch (e: Exception) {
                runOnUiThread {
                    stopAudio()
                    keepAlive(false)
                    status.text = "❌ ${e.message}"
                }
            }
        }.start()
    }

    private fun stopRec() {
        val ip = phoneIp ?: return
        if (recorder == null) { status.text = "Not recording"; return }
        if (busy) return
        busy = true

        stopAudio() // stop the microphone at the same moment as the video
        ui.removeCallbacks(tick)
        status.text = "Stopping..."

        Thread {
            try {
                get(ip, "/stop")
                var st: String? = waitStatus(ip, 20000) { it == "stopped" || it.startsWith("error") }
                if (st == null || st.startsWith("error")) throw Exception(st ?: "video was not saved")

                post("Sending sound to phone...")
                val reply = uploadAudio(ip, audioFile, audioLeadMs + syncMs)
                if (reply.startsWith("error")) throw Exception(reply)

                post("Phone is adding the sound...")
                st = waitStatus(ip, 120000) { it.startsWith("ready") || it.startsWith("error") }
                if (st == null || !st.startsWith("ready")) throw Exception(st ?: "merge timed out")
                val name = st.removePrefix("ready: ")

                post("Downloading video...")
                val where = download(ip, name) { pct -> post("Downloading $pct%") }
                post("✅ Saved on watch:\n$where")
            } catch (e: Exception) {
                post("❌ ${e.message}")
            } finally {
                busy = false
                runOnUiThread { keepAlive(false) }
            }
        }.start()
    }

    private fun playLast() {
        val uri = lastSavedUri
        if (uri == null) {
            status.text = "No video yet (or saved in app folder)"
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "video/mp4")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            status.text = "No video player on this watch"
        }
    }
}
