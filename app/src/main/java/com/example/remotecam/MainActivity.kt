package com.example.remotecam

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** No screen of its own: opens the tab you used last (Cam or Recorder). */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cls = if (Tabs.startTab(this) == Tabs.CAM) CamActivity::class.java else RecorderActivity::class.java
        startActivity(Intent(this, cls))
        finish()
    }
}
