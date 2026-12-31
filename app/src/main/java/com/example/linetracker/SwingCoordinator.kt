package com.example.linetracker

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** All timing state and gesture scheduling run on the main looper. */
class SwingCoordinator(
    context: Context,
    private val width: Int,
    private val height: Int,
    private val status: (String) -> Unit
) {
    private val prefs = context.getSharedPreferences("swing_timing", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val model = SwingTimingModel()
    private val io = Executors.newSingleThreadExecutor()
    private val eventFile = File(context.cacheDir, "SwingTiming_${System.currentTimeMillis()}.jsonl")
    private val writer = eventFile.bufferedWriter()
    private var enabled = false
    val isEnabled: Boolean get() = enabled
    private var enabledAt = 0L
    private var targetY = 0.60f
    private var latency = 70L
    private var decision: SwingTimingModel.Decision? = null
    private var scheduledAt = -1L
    private var lastProcessed = -1L
    private var lastDispatchAt = -1L
    private var rated = true
    private var lastStatus = ""
    private var closed = false
    private val fire = Runnable { dispatch() }

    private fun report(message: String) {
        if (message != lastStatus) {
            lastStatus = message
            status(message)
        }
    }
    private fun event(kind: String, detail: String, due: Long = -1, crossing: Long = -1, late: Long = 0) {
        if (closed) return
        val time = SystemClock.elapsedRealtime()
        val row = JSONObject().apply {
            put("t_elapsed_ms", time); put("event", kind); put("detail", detail)
            if (due >= 0) put("due_elapsed_ms", due)
            if (crossing >= 0) put("crossing_elapsed_ms", crossing)
            if (late != 0L) put("lateness_ms", late)
        }.toString()
        Log.i("SwingTiming", row)
        io.execute { try { writer.write(row); writer.newLine(); writer.flush() } catch (e: Exception) {
            Log.w("SwingTiming", "진단 저장 실패", e)
        } }
    }
    fun hasTarget(): Boolean = prefs.contains("x") && prefs.contains("y") &&
        !prefs.getString("package", null).isNullOrBlank()
    fun saveTarget(x: Float, y: Float, pkg: String) {
        setEnabled(false)
        prefs.edit().putFloat("x", x.coerceIn(0f, 1f)).putFloat("y", y.coerceIn(0f, 1f))
            .putString("package", pkg).apply()
    }
    fun setEnabled(value: Boolean): Boolean {
        cancel()
        model.reset()
        lastProcessed = -1
        enabled = false
        if (!value) {
            report("자동 타격 꺼짐")
            return false
        }
        val service = AutoSwingAccessibilityService.instance
        val pkg = prefs.getString("package", null)
        if (!hasTarget() || service == null || pkg == null || service.foregroundPackage != pkg) {
            report("게임에서 버튼 위치와 접근성을 확인하세요")
            return false
        }
        enabledAt = SystemClock.elapsedRealtime()
        enabled = true
        event("armed", "사용자 활성화")
        report("자동 타격 대기")
        return true
    }
    fun configure(y: Float, delay: Long) {
        targetY = y.coerceIn(0.50f, 0.62f)
        latency = delay.coerceIn(0, 150)
        cancel()
        model.reset()
        lastProcessed = -1
        if (enabled) { enabledAt = SystemClock.elapsedRealtime(); report("설정 변경 · 대기") }
    }
    fun feedback(value: Int): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastDispatchAt < 0 || now-lastDispatchAt < 700 || now-lastDispatchAt > 12000 || rated) return false
        rated = true
        event("user_feedback", when { value < 0 -> "early"; value > 0 -> "late"; else -> "on_time" })
        return true
    }
    private fun cancel() {
        main.removeCallbacks(fire)
        scheduledAt = -1
        decision = null
    }
    fun onFrame(t: Long, hit: BallDetectionResult?) {
        if (!enabled || t < enabledAt || closed) return
        val now = SystemClock.elapsedRealtime()
        if (t > now || now-t > 55) {
            cancel(); model.missing(now); return
        }
        val pkg = prefs.getString("package", null)
        if (pkg == null || AutoSwingAccessibilityService.instance?.foregroundPackage != pkg) {
            setEnabled(false); report("대상 게임 변경 · 자동 타격 해제"); return
        }
        if (hit == null || hit.isPredicted) {
            model.missing(t)
            if (!model.fresh(now)) cancel()
            return
        }
        val left = (0.45-0.42)/0.16*152
        val right = (0.55-0.42)/0.16*152
        val line = (targetY-0.24)/0.51*275
        var d: SwingTimingModel.Decision? = null
        for (p in hit.observations) {
            if (p.timeMs <= lastProcessed || p.timeMs < enabledAt) continue
            d = model.observe(p.timeMs, p.roiX.toDouble(), p.roiY.toDouble(), p.score,
                left, right, line, latency)
            lastProcessed = p.timeMs
        }
        if (d == null) { cancel(); return }
        if (now-d.dueMs > 18) {
            cancel()
            if (lastStatus != "타이밍 지연 · 이번 공 건너뜀")
                event("late_skip", "관측 시점이 늦음", d.dueMs, d.crossingMs, now-d.dueMs)
            report("타이밍 지연 · 이번 공 건너뜀")
            return
        }
        decision = d
        if (scheduledAt < 0 || kotlin.math.abs(scheduledAt-d.dueMs) >= 6) {
            main.removeCallbacks(fire)
            scheduledAt = d.dueMs
            main.postDelayed(fire, (d.dueMs-now).coerceAtLeast(0))
        }
        report("타격 시점 계산 중")
    }
    private fun dispatch() {
        scheduledAt = -1
        val d = decision ?: return
        val now = SystemClock.elapsedRealtime()
        if (!enabled || !model.fresh(now) || now-d.dueMs > 18) {
            cancel(); report("관측 만료 · 타격 생략"); return
        }
        if (d.dueMs-now > 2) {
            scheduledAt = d.dueMs
            main.postDelayed(fire, d.dueMs-now)
            return
        }
        val pkg = prefs.getString("package", null)
        val service = AutoSwingAccessibilityService.instance
        if (pkg == null || service == null || service.foregroundPackage != pkg) {
            cancel(); report("대상 게임 확인 실패"); return
        }
        val x = prefs.getFloat("x", 0f) * width
        val y = prefs.getFloat("y", 0f) * height
        model.markFired()
        cancel()
        val accepted = service.performSwingTap(x, y, pkg) { state, duration ->
            if (!closed) {
                event("gesture_$state", "gesture_duration_ms=$duration", d.dueMs, d.crossingMs)
                report(if (state == "completed") "터치 전달 완료" else "터치 취소")
            }
        }
        if (accepted) { lastDispatchAt = now; rated = false }
        event(if (accepted) "dispatch" else "rejected", "현재 관측 기반", d.dueMs, d.crossingMs, now-d.dueMs)
        report(if (accepted) "타격 터치 전송" else "터치 전송 실패")
    }
    fun close(save: (File) -> Unit) {
        if (closed) return
        enabled = false
        cancel()
        event("closed", "서비스 종료")
        closed = true
        io.execute {
            try { writer.close(); if (eventFile.length() > 0) save(eventFile) else eventFile.delete() }
            catch (e: Exception) { Log.w("SwingTiming", "진단 내보내기 실패", e) }
        }
        io.shutdown()
    }
}
