package com.example.screenrec

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** Recording cholar shomoy Volume Down duibar chaple pause/resume toggle kore. */
class KeyService : AccessibilityService() {

    private var last = 0L

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(e: KeyEvent): Boolean {
        if (!RecorderService.active) return false // recording na cholle volume normal kaj kore
        if (!getSharedPreferences("rec", MODE_PRIVATE).getBoolean("vk", false)) return false
        if (e.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && e.keyCode != KeyEvent.KEYCODE_VOLUME_UP) return false

        if (e.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN &&
            e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
            val now = SystemClock.uptimeMillis()
            if (now - last < 600) {
                last = 0
                try {
                    startService(Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_TOGGLE))
                } catch (_: Exception) {}
            } else last = now
        }
        return true // volume HUD jeno video-te na ashe
    }
}
