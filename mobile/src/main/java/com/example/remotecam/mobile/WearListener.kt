package com.example.remotecam.mobile

import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

class WearListener : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == "/cmd/ping") {
            Wearable.getMessageClient(this)
                .sendMessage(event.sourceNodeId, "/reply/pong", "pong".toByteArray())
        }
    }
}
