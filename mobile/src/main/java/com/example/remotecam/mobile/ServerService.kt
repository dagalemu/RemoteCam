package com.example.remotecam.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.concurrent.thread

const val PORT = 8080

/** State shared between the service and the phone screen (same process). */
object RcState {
    @Volatile var running = false
    @Volatile var status = "idle"
    @Volatile var accumMs = 0L      // recorded time before the current segment
    @Volatile var segStart = 0L     // start of the current recording segment (elapsedRealtime)
    @Volatile var watchName = ""    // name the watch sent about itself
    @Volatile var lastSeen = 0L     // last time the watch talked to us (elapsedRealtime)
    @Volatile var everSeen = false  // has any watch connected since the app started
    @Volatile var syncMs = 0        // sound sync nudge set on the phone (+ = sound earlier)

    /** Connected = the watch spoke to us in the last 10 seconds. */
    fun connected(): Boolean = everSeen && SystemClock.elapsedRealtime() - lastSeen < 10_000

    fun recordedMs(): Long =
        accumMs + if (status == "recording") SystemClock.elapsedRealtime() - segStart else 0L
}

/**
 * Foreground service on the phone:
 *  - HTTP server for the watch (commands, live preview, audio upload, video download)
 *  - records video (no audio) with the back camera
 *  - merges the watch's audio into the video
 */
class ServerService : LifecycleService() {

    private var server: ServerSocket? = null
    @Volatile private var running = false
    private val main = Handler(Looper.getMainLooper())

    private var status: String
        get() = RcState.status
        set(v) { RcState.status = v }
    @Volatile private var startedAt = 0L
    @Volatile private var cmdAt = 0L
    @Volatile private var startDelayMs = 0L
    @Volatile private var currentName = ""
    @Volatile private var lastUri: Uri? = null

    private var recording: Recording? = null
    private var provider: ProcessCameraProvider? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var bound = false
    private var binding = false
    private val pending = mutableListOf<() -> Unit>()
    private val analysisExecutor = Executors.newSingleThreadExecutor()

    @Volatile private var latestJpeg: ByteArray? = null
    @Volatile private var lastFrameAt = 0L
    @Volatile private var lastPreviewAsk = 0L
    private var idleStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startForeground(1, buildNotification("Waiting for commands from the watch"))
        RcState.running = true
        RcState.syncMs = getSharedPreferences("cfg", MODE_PRIVATE).getInt("sync", 0)
        if (!running) {
            running = true
            thread { runServer() }
        }
        if (!idleStarted) {
            idleStarted = true
            main.postDelayed(idleCheck, 3000)
        }
        return START_STICKY
    }

    // ============================ HTTP server ============================

    private fun runServer() {
        try {
            val ss = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(PORT))
            }
            server = ss
            while (running) {
                val client = ss.accept()
                thread { handle(client) }
            }
        } catch (e: Exception) {
            // server closed or port problem
        }
    }

    private fun readLine(ins: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = ins.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = when (code) { 200 -> "OK"; 204 -> "No Content"; 404 -> "Not Found"; else -> "Error" }
        out.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\n" +
                "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray()
        )
        out.write(body)
        out.flush()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 60000
            val ins = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()

            val requestLine = readLine(ins) ?: return
            val parts = requestLine.split(" ")
            val method = parts[0]
            val path = parts.getOrElse(1) { "/" }.substringBefore('?')
            val headers = mutableMapOf<String, String>()
            while (true) {
                val h = readLine(ins) ?: break
                if (h.isEmpty()) break
                val i = h.indexOf(':')
                if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
            }

            // every request from the watch carries its name: this is how the phone knows it is connected
            headers["x-watch"]?.let {
                try { RcState.watchName = URLDecoder.decode(it, "UTF-8").take(40) } catch (e: Exception) {}
            }
            if (headers.containsKey("x-watch")) {
                RcState.lastSeen = SystemClock.elapsedRealtime()
                RcState.everSeen = true
            }

            when {
                path == "/preview" -> {
                    lastPreviewAsk = SystemClock.elapsedRealtime()
                    if (!bound && !binding && status != "recording") main.post { ensureBound() }
                    val jpg = latestJpeg
                    if (jpg == null) respond(out, 204, "text/plain", ByteArray(0))
                    else respond(out, 200, "image/jpeg", jpg)
                }

                path == "/audio" && method == "POST" -> {
                    val len = headers["content-length"]?.toLongOrNull() ?: -1L
                    val lead = headers["x-lead-ms"]?.toLongOrNull() ?: 0L
                    if (len <= 0 || lastUri == null || status != "stopped") {
                        respond(out, 200, "text/plain", "error: bad audio request (status=$status)".toByteArray())
                    } else {
                        val f = File(cacheDir, "audio_in.m4a")
                        var remaining = len
                        FileOutputStream(f).use { fo ->
                            val buf = ByteArray(16384)
                            while (remaining > 0) {
                                val n = ins.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                                if (n < 0) break
                                fo.write(buf, 0, n)
                                remaining -= n
                            }
                        }
                        if (remaining > 0) {
                            respond(out, 200, "text/plain", "error: audio upload incomplete".toByteArray())
                        } else {
                            status = "muxing"
                            respond(out, 200, "text/plain", "muxing".toByteArray())
                            runMux(f, lead)
                        }
                    }
                }

                else -> {
                    val body = when {
                        path.startsWith("/ping") -> "pong"
                        path.startsWith("/name") -> "RemoteCam:${Build.MANUFACTURER} ${Build.MODEL}"
                        path.startsWith("/start") -> { cmdAt = SystemClock.elapsedRealtime(); main.post { startRecording() }; "starting" }
                        path.startsWith("/stop") -> { main.post { stopRecording() }; "stopping" }
                        path.startsWith("/pause") -> { main.post { pauseRecording() }; "pausing" }
                        path.startsWith("/resume") -> { main.post { resumeRecording() }; "resuming" }
                        path.startsWith("/status") -> statusText()
                        else -> "unknown command"
                    }
                    respond(out, 200, "text/plain", body.toByteArray())
                }
            }
        }
    }

    private fun statusText(): String =
        if (status == "recording") "recording ${RcState.recordedMs() / 1000}s"
        else status

    // ============================ Camera ============================

    private fun ensureBound(onReady: (() -> Unit)? = null) {
        if (bound) { onReady?.invoke(); return }
        if (onReady != null) pending += onReady
        if (binding) return
        binding = true

        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val p = future.get()
                provider = p

                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            Quality.HD,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                        )
                    )
                    .build()
                val vc = VideoCapture.withOutput(recorder)

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(analysisExecutor) { img -> handleFrame(img) }

                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, vc, analysis)
                videoCapture = vc
                bound = true
                binding = false

                val todo = pending.toList()
                pending.clear()
                todo.forEach { it() }
            } catch (e: Exception) {
                binding = false
                pending.clear()
                status = "error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun unbind() {
        try { provider?.unbindAll() } catch (e: Exception) {}
        bound = false
        videoCapture = null
        latestJpeg = null
    }

    /** Camera is only kept on while the watch is looking at the preview or recording. */
    private val idleCheck = object : Runnable {
        override fun run() {
            val busy = status == "recording" || status == "starting" || status == "paused"
            if (bound && !busy && SystemClock.elapsedRealtime() - lastPreviewAsk > 10_000) unbind()
            main.postDelayed(this, 3000)
        }
    }

    /** Turns each camera frame into a small JPEG for the watch preview. */
    private fun handleFrame(img: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < 130) return
            lastFrameAt = now

            val bmp = img.toBitmap()
            val scale = 320f / maxOf(bmp.width, bmp.height)
            val m = Matrix().apply {
                postRotate(img.imageInfo.rotationDegrees.toFloat())
                postScale(scale, scale)
            }
            val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            val baos = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, 55, baos)
            latestJpeg = baos.toByteArray()
            if (out !== bmp) out.recycle()
            bmp.recycle()
        } catch (e: Exception) {
            // skip this frame
        } finally {
            img.close()
        }
    }

    private fun startRecording() {
        if (status == "recording" || status == "starting") return
        status = "starting"
        RcState.accumMs = 0L
        lastPreviewAsk = SystemClock.elapsedRealtime()
        ensureBound { doStart() }
    }

    private fun doStart() {
        val vc = videoCapture
        if (vc == null) {
            status = "error: camera not ready"
            return
        }
        try {
            currentName = "remotecam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, currentName)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/RemoteCam")
            }
            val output = MediaStoreOutputOptions.Builder(
                contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            ).setContentValues(values).build()

            // No withAudioEnabled(): the sound comes from the watch.
            recording = vc.output.prepareRecording(this, output)
                .start(ContextCompat.getMainExecutor(this)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            startedAt = SystemClock.elapsedRealtime()
                            startDelayMs = startedAt - cmdAt
                            RcState.accumMs = 0L
                            RcState.segStart = startedAt
                            status = "recording"
                            updateNotification("Recording from watch")
                        }
                        is VideoRecordEvent.Finalize -> {
                            recording = null
                            if (event.hasError()) {
                                status = "error: code ${event.error}"
                            } else {
                                lastUri = event.outputResults.outputUri
                                status = "stopped"
                            }
                            updateNotification("Waiting for commands from the watch")
                        }
                        else -> {}
                    }
                }
        } catch (e: Exception) {
            status = "error: ${e.message}"
        }
    }

    private fun stopRecording() {
        recording?.stop()
    }

    /** Pause: the paused part is cut out of the video (jump cut), no gap is left. */
    private fun pauseRecording() {
        val r = recording ?: return
        if (status != "recording") return
        r.pause()
        RcState.accumMs += SystemClock.elapsedRealtime() - RcState.segStart
        status = "paused"
        updateNotification("Paused")
    }

    private fun resumeRecording() {
        val r = recording ?: return
        if (status != "paused") return
        r.resume()
        RcState.segStart = SystemClock.elapsedRealtime()
        status = "recording"
        updateNotification("Recording from watch")
    }

    // ============================ Merge video + watch audio ============================

    private fun runMux(audio: File, leadMs: Long) {
        val uri = lastUri
        if (uri == null) {
            status = "error: no video"
            return
        }
        try {
            // audio starts earlier than the video by: lead (watch side) + camera start delay (phone side)
            // plus the sound-sync nudge that is set on the phone
            val trimUs = (leadMs + startDelayMs + RcState.syncMs) * 1000L
            val out = muxFinal(uri, audio, trimUs)

            val name = "${currentName}_sound.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/RemoteCam")
            }
            val galleryUri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (galleryUri != null) {
                contentResolver.openOutputStream(galleryUri)?.use { o ->
                    out.inputStream().use { it.copyTo(o) }
                }
                try { contentResolver.delete(uri, null, null) } catch (e: Exception) {} // remove silent copy
            }
            out.delete()
            status = "ready: $name"
        } catch (e: Exception) {
            status = "error: mux ${e.message}"
        }
    }

    private fun muxFinal(videoUri: Uri, audioFile: File, trimUs: Long): File {
        val outFile = File(cacheDir, "final.mp4")
        if (outFile.exists()) outFile.delete()

        val mmr = MediaMetadataRetriever()
        mmr.setDataSource(this, videoUri)
        val rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3_600_000L
        mmr.release()
        val videoDurUs = durMs * 1000L

        val vEx = MediaExtractor()
        val aEx = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            vEx.setDataSource(this, videoUri, null)
            aEx.setDataSource(audioFile.absolutePath)

            fun findTrack(ex: MediaExtractor, prefix: String): Int {
                for (i in 0 until ex.trackCount) {
                    val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith(prefix)) return i
                }
                return -1
            }
            val vT = findTrack(vEx, "video/")
            val aT = findTrack(aEx, "audio/")
            if (vT < 0) throw IllegalStateException("no video track")
            if (aT < 0) throw IllegalStateException("no audio track")
            vEx.selectTrack(vT)
            aEx.selectTrack(aT)

            val m = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            m.setOrientationHint(rotation)
            val vOut = m.addTrack(vEx.getTrackFormat(vT))
            val aOut = m.addTrack(aEx.getTrackFormat(aT))
            m.start()

            val vBase = maxOf(vEx.sampleTime, 0L)
            val buf = ByteBuffer.allocate(4 * 1024 * 1024)
            val info = MediaCodec.BufferInfo()
            var vDone = false
            var aDone = false

            while (true) {
                val vt = if (vDone) -1L else vEx.sampleTime
                val ast = if (aDone) -1L else aEx.sampleTime
                if (!vDone && vt < 0) vDone = true
                if (!aDone && ast < 0) aDone = true
                if (vDone && aDone) break

                val vRel = vt - vBase
                val aPts = ast - trimUs
                val takeVideo = !vDone && (aDone || vRel <= aPts)

                if (takeVideo) {
                    val size = vEx.readSampleData(buf, 0)
                    info.set(0, size, vRel, vEx.sampleFlags)
                    m.writeSampleData(vOut, buf, info)
                    vEx.advance()
                } else {
                    if (aPts > videoDurUs) {
                        aDone = true
                    } else if (aPts < 0) {
                        aEx.advance() // sound that happened before the video started
                    } else {
                        val size = aEx.readSampleData(buf, 0)
                        info.set(0, size, aPts, aEx.sampleFlags)
                        m.writeSampleData(aOut, buf, info)
                        aEx.advance()
                    }
                }
            }
            m.stop()
        } finally {
            try { muxer?.release() } catch (e: Exception) {}
            vEx.release()
            aEx.release()
        }
        return outFile
    }

    // ============================ Notification ============================

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("remotecam", "RemoteCam", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, "remotecam")
            .setContentTitle("RemoteCam is ready")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
    }

    private fun updateNotification(text: String) {
        try {
            getSystemService(NotificationManager::class.java).notify(1, buildNotification(text))
        } catch (e: Exception) {}
    }

    override fun onDestroy() {
        running = false
        RcState.running = false
        RcState.status = "idle"
        main.removeCallbacks(idleCheck)
        recording?.stop()
        unbind()
        try { server?.close() } catch (e: Exception) {}
        super.onDestroy()
    }
}
