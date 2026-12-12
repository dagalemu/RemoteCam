package com.example.remotecam.wear

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable

class MainActivity : Activity(), MessageClient.OnMessageReceivedListener {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            text = "Tap Ping"
            gravity = Gravity.CENTER
            textSize = 16f
        }
        val button = Button(this).apply {
            text = "Ping phone"
            setOnClickListener { ping() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            addView(status)
            addView(button)
        })
    }

    private fun ping() {
        status.text = "Looking for phone..."
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    status.text = "No phone connected"
                    return@addOnSuccessListener
                }
                nodes.forEach { node ->
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, "/cmd/ping", ByteArray(0))
                }
                status.text = "Sent, waiting..."
            }
            .addOnFailureListener { status.text = "Error: ${it.message}" }
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == "/reply/pong") {
            runOnUiThread { status.text = "Phone replied: pong ✅" }
        }
    }

    override fun onResume() {
        super.onResume()
        Wearable.getMessageClient(this).addListener(this)
    }

    override fun onPause() {
        super.onPause()
        Wearable.getMessageClient(this).removeListener(this)
    }
}
