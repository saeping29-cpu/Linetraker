package com.example.linetracker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

class AutoSwingAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: AutoSwingAccessibilityService? = null
            private set
    }
    @Volatile var foregroundPackage: String? = null
        private set
    private var inFlight = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        foregroundPackage = null
        instance = this
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // Overlay views belong to this app. An actual activity change still disarms targeting.
        if (pkg == packageName && event.className?.toString()?.contains("MainActivity") != true) return
        foregroundPackage = pkg
    }
    override fun onInterrupt() { foregroundPackage = null }
    override fun onDestroy() {
        if (instance === this) instance = null
        foregroundPackage = null
        super.onDestroy()
    }
    /** Called on the main thread. Completion reports gesture delivery, not game hit confirmation. */
    fun performSwingTap(x: Float, y: Float, expectedPackage: String, done: (String, Long) -> Unit): Boolean {
        if (inFlight || foregroundPackage != expectedPackage) return false
        val started = SystemClock.elapsedRealtime()
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 25L)).build()
        inFlight = true
        val accepted = try {
            dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    inFlight = false
                    done("completed", SystemClock.elapsedRealtime() - started)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    inFlight = false
                    done("cancelled", SystemClock.elapsedRealtime() - started)
                }
            }, null)
        } catch (_: Exception) { false }
        if (!accepted) inFlight = false
        return accepted
    }
}
