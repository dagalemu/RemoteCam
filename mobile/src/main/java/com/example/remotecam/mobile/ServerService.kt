package com.example.remotecam.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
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
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

const val PORT = 8080

/**
 * Foreground service: runs a small HTTP server for the watch and records video
 * (no audio) with the phone camera, even when the phone screen is off.
 */
class ServerService : LifecycleService() {

    private var server: ServerSocket? = null
    @Volatile private var running = false
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var status = "idle"
    @Volatile private var startedAt = 0L
    private var recording: Recording? = null
    private var provider: ProcessCameraProvider? = null
    var lastUri: Uri? = null // used later to send the video to the watch

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startForeground(1, buildNotification())
        if (!running) {
            running = true
            thread { runServer() }
        }
        return START_STICKY
    }

    // ---------------- HTTP server ----------------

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

    private fun handle(socket: Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val path = requestLine.split(" ").getOrNull(1) ?: "/"
            while (true) { // skip headers
                val h = reader.readLine()
                if (h.isNullOrEmpty()) break
            }
            val body = when {
                path.startsWith("/ping") -> "pong"
                path.startsWith("/name") -> "RemoteCam:${Build.MANUFACTURER} ${Build.MODEL}"
                path.startsWith("/start") -> { main.post { startRecording() }; "starting" }
                path.startsWith("/stop") -> { main.post { stopRecording() }; "stopping" }
                path.startsWith("/status") -> statusText()
                else -> "unknown command"
            }
            val bytes = body.toByteArray()
            val out = s.getOutputStream()
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" +
                    "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray()
            )
            out.write(bytes)
            out.flush()
        }
    }

    private fun statusText(): String =
        if (status == "recording") {
            "recording ${(SystemClock.elapsedRealtime() - startedAt) / 1000}s"
        } else status

    // ---------------- Camera ----------------

    private fun startRecording() {
        if (status == "recording" || status == "starting") return
        status = "starting"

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
                val videoCapture = VideoCapture.withOutput(recorder)

                p.unbindAll()
                p.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, videoCapture)

                val name = "remotecam_" +
                    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/RemoteCam")
                }
                val output = MediaStoreOutputOptions.Builder(
                    contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ).setContentValues(values).build()

                // No withAudioEnabled(): the sound will come from the watch later.
                recording = recorder.prepareRecording(this, output)
                    .start(ContextCompat.getMainExecutor(this)) { event ->
                        when (event) {
                            is VideoRecordEvent.Start -> {
                                startedAt = SystemClock.elapsedRealtime()
                                status = "recording"
                            }
                            is VideoRecordEvent.Finalize -> {
                                recording = null
                                provider?.unbindAll()
                                if (event.hasError()) {
                                    status = "error: code ${event.error}"
                                } else {
                                    lastUri = event.outputResults.outputUri
                                    status = "saved: $name.mp4"
                                }
                            }
                            else -> {}
                        }
                    }
            } catch (e: Exception) {
                status = "error: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopRecording() {
        recording?.stop()
    }

    // ---------------- Notification ----------------

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("remotecam", "RemoteCam", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, "remotecam")
            .setContentTitle("RemoteCam is armed")
            .setContentText("Waiting for commands from the watch")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
    }

    override fun onDestroy() {
        running = false
        recording?.stop()
        try { server?.close() } catch (e: Exception) {}
        super.onDestroy()
    }
}
