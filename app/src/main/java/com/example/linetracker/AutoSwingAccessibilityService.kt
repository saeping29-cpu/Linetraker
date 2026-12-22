package com.example.linetracker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

class AutoSwingAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AutoSwingAccessibilityService? = null
    }

    private var lastSwingTimestamp = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 별도 이벤트 처리 불필요 (제스처 디스패치 전용)
    }

    override fun onInterrupt() {
        instance = null
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    /**
     * 지정된 화면 좌표(x, y)에 짧은 탭(스윙) 제스처 실행
     * 중복 스윙 방지를 위해 1200ms 쿨다운 적용
     */
    fun performSwingTap(x: Float, y: Float): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSwingTimestamp < 900L) return false

        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 25L)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()

        val accepted = dispatchGesture(gesture, null, null)
        if (accepted) lastSwingTimestamp = now
        return accepted
    }
}
