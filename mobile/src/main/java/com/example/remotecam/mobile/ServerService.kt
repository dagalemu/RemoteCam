package com.example.remotecam.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

const val PORT = 8080

/** Runs a tiny HTTP server so the watch can send commands to the phone. */
class ServerService : Service() {

    private var server: ServerSocket? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification())
        if (!running) {
            running = true
            thread { runServer() }
        }
        return START_STICKY
    }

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
            val body = if (path.startsWith("/ping")) "pong" else "unknown command"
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

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("remotecam", "RemoteCam", NotificationManager.IMPORTANCE_LOW)
        )
        return Notification.Builder(this, "remotecam")
            .setContentTitle("RemoteCam is running")
            .setContentText("Waiting for the watch on port $PORT")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
    }

    override fun onDestroy() {
        running = false
        try { server?.close() } catch (e: Exception) {}
        super.onDestroy()
    }
}
