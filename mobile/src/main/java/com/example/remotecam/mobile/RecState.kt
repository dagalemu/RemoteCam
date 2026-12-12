package com.example.remotecam.mobile

import android.os.SystemClock

/** Small shared state so the phone screen can show what the service is doing. */
object RecState {
    @Volatile var serviceRunning = false
    @Volatile var state = "idle" // idle, starting, recording, paused, stopped, muxing, ready, error
    @Volatile var accumulatedMs = 0L
    @Volatile var segStart = 0L

    fun elapsedMs(): Long =
        if (state == "recording") accumulatedMs + (SystemClock.elapsedRealtime() - segStart)
        else accumulatedMs
}
