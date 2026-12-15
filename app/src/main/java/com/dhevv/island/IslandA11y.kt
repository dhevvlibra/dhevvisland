package com.dhevv.island

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Host TERBAIK: window TYPE_ACCESSIBILITY_OVERLAY.
 *  - tampil di atas status bar, jadi island bisa ditap (overlay biasa ada di bawah status bar)
 *  - window gambar tidak perlu di-resize -> tidak ada patah di awal animasi
 *  - jauh lebih jarang dimatikan HyperOS
 * Service ini tidak membaca isi layar apa pun.
 */
class IslandA11y : AccessibilityService() {

    private var overlay: IslandOverlay? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        Island.a11yActive = true
        try {
            stopService(Intent(this, IslandService::class.java))
        } catch (_: Exception) {
        }
        val o = IslandOverlay(this, a11y = true)
        overlay = o
        Island.overlay = o
        o.start()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        overlay?.let {
            it.stop()
            if (Island.overlay === it) Island.overlay = null
        }
        overlay = null
        Island.a11yActive = false
    }
}
