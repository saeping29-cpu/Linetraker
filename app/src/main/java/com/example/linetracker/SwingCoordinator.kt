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
    private val io = Executors.newSingleThreadExecutor()
    private val eventFile = File(context.cacheDir, "SwingTiming_${System.currentTimeMillis()}.jsonl")
    private val writer = eventFile.bufferedWriter()
    private val contactPlanner = ContactSwingPlanner()
    private var contactFirst = false
    private val strikePolicy = StrikeDecisionPolicy(try {
        context.assets.open("strike_calibration.properties").use { ProbabilityCalibration.load(it) }
    } catch (_: Exception) { null })
    private var lastCalibrationSamplePitch = -1L
    private var rawDecision: PitchForecastModel.Forecast? = null
    private var contactScheduledAt = -1L
    private var lastContactScheduled = -1L
    private val contactFire = Runnable { dispatchContact() }
    private var enabled = false
    val isEnabled: Boolean get() = enabled
    private var enabledAt = 0L
    private var targetY = 0.60f
    private var latency = 70L
    private var decision: PitchForecastModel.Forecast? = null
    private var latestGuess: GameGuessHitDetector.Reading? = null
    private var loggedGuessFirst = -1L
    private var loggedGuessCall: PitchForecastModel.Call? = null
    private var scheduledAt = -1L
    private var lastAttemptPitch = -1L
    private var lastAttemptAt = -1L
    private var lastDispatchAt = -1L
    private var rated = true
    private var lastStatus = ""
    private var lastScheduledPitch = -1L
    private var lastCrossedPitch = -1L
    private val diagnosticTimes = HashMap<String, Long>()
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
    private fun diagnostic(kind: String, detail: String, due: Long = -1, crossing: Long = -1) {
        val now = SystemClock.elapsedRealtime()
        val previous = diagnosticTimes[kind] ?: -1L
        if (previous < 0 || now - previous >= 2000) {
            diagnosticTimes[kind] = now
            event(kind, detail, due, crossing)
        }
    }
    fun hasTarget(): Boolean = prefs.contains("x") && prefs.contains("y") &&
        !prefs.getString("package", null).isNullOrBlank()
    fun saveTarget(x: Float, y: Float, pkg: String) {
        setEnabled(false)
        prefs.edit().putFloat("x", x.coerceIn(0f, 1f)).putFloat("y", y.coerceIn(0f, 1f))
            .putString("package", pkg).apply()
    }
    fun setContactFirst(value: Boolean) {
        if (contactFirst == value) return
        contactFirst = value
        strikePolicy.reset()
        cancel()
        contactPlanner.reset()
        if (enabled) {
            enabledAt = SystemClock.elapsedRealtime()
            report("타격 모드 변경 · 대기")
        }
    }
    fun setEnabled(value: Boolean): Boolean {
        cancel()
        contactPlanner.reset()
        enabled = false
        strikePolicy.reset()
        if (!value) {
            report("자동 타격 꺼짐")
            return false
        }
        val service = AutoSwingAccessibilityService.instance
        val pkg = prefs.getString("package", null)
        if (!hasTarget() || service == null || pkg == null || service.foregroundPackage != pkg) {
            diagnostic("arm_rejected", "target=${hasTarget()}; accessibility=${service != null}; game_match=${pkg != null && service?.foregroundPackage == pkg}")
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
        contactPlanner.reset()
        if (enabled) { enabledAt = SystemClock.elapsedRealtime(); report("설정 변경 · 대기") }
    }
    fun feedback(value: Int): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (lastDispatchAt < 0 || now-lastDispatchAt < 700 || now-lastDispatchAt > 12000 || rated) return false
        rated = true
        event("user_feedback", when { value < 0 -> "early"; value > 0 -> "late"; else -> "on_time" })
        return true
    }
    private fun cancelContact() {
        main.removeCallbacks(contactFire)
        contactScheduledAt = -1
    }
    private fun cancel() {
        cancelContact()
        main.removeCallbacks(fire)
        scheduledAt = -1
        decision = null
        rawDecision = null
    }
    fun onFrame(t: Long, hit: BallDetectionResult?, blocked: Boolean, guess: GameGuessHitDetector.Reading?) {
        if (!enabled || t < enabledAt || closed) return
        val now = SystemClock.elapsedRealtime()
        latestGuess = guess?.takeIf { it.valid(now) }
        val observedGuess = latestGuess
        if (observedGuess != null && (observedGuess.firstMs != loggedGuessFirst ||
                observedGuess.call != loggedGuessCall)) {
            loggedGuessFirst = observedGuess.firstMs
            loggedGuessCall = observedGuess.call
            event(if (observedGuess.call == PitchForecastModel.Call.STRIKE) "guess_hit_strike" else "guess_hit_ball",
                "mark_first_elapsed_ms=${observedGuess.firstMs}")
        }
        val pendingRaw = rawDecision
        if (pendingRaw != null &&
            strikePolicy.evaluate(pendingRaw, latestGuess, now) != PitchForecastModel.Call.STRIKE) cancel()
        if (t > now || now-t > PitchForecastModel.MAX_FRAME_AGE_MS) {
            cancel()
            contactPlanner.reset()
            diagnostic("stale_frame", "capture_to_decision_ms=${now-t}")
            report("프레임 처리 지연 · 대기")
            return
        }
        val pkg = prefs.getString("package", null)
        if (pkg == null || AutoSwingAccessibilityService.instance?.foregroundPackage != pkg) {
            setEnabled(false); report("대상 게임 변경 · 자동 타격 해제"); return
        }
        if (blocked) {
            cancel()
            strikePolicy.reset()
            contactPlanner.reset()
            diagnostic("scene_blocked", "camera_or_scene_changed")
            return
        }
        if (contactFirst) {
            if (hit != null && !hit.isPredicted) {
                for (point in hit.observations) {
                    if (point.timeMs >= enabledAt) contactPlanner.observe(
                        point.timeMs, point.roiX.toDouble(), point.roiY.toDouble(), point.score)
                }
            }
            scheduleContact(now)
            return
        }
        if (hit == null) {
            val pending = decision
            if (SwingDeadline.canBridgeMissing(pending, now, latency, false)) {
                // Keep the last measured strike reservation across a short miss.
                // dispatch() rechecks freshness, package and deadline.
                if (SwingDeadline.decide(pending, now, latency) == SwingDeadline.Action.FIRE) {
                    main.removeCallbacks(fire)
                    dispatch()
                }
            } else {
                cancel()
                diagnostic("no_detection", "capture_to_decision_ms=${now-t}")
            }
            return
        }
        if (hit.isPredicted) { cancel(); return }
        val raw = hit.forecast
        if (raw != null && !raw.crossed && raw.etaMs in 65.0..95.0 &&
            raw.pitchId != lastCalibrationSamplePitch && raw.rawStrikeProbability.isFinite()) {
            lastCalibrationSamplePitch = raw.pitchId
            event("calibration_sample", "pitch_id=${raw.pitchId} raw_probability=${raw.rawStrikeProbability} eta_ms=${raw.etaMs}")
        }
        val call = strikePolicy.evaluate(raw, latestGuess, now)
        val d = raw?.withCall(call)
        // Predictions are computed on the vision thread from every measured frame.
        if (d == null || d.firstMs < enabledAt || kotlin.math.abs(hit.predictedImpactY / height - targetY) > .002f) {
            cancel()
            if (d == null) diagnostic("no_forecast", "score=${hit.confidence}; frame_age_ms=${now-t}")
            else diagnostic("forecast_not_ready", "first_ms=${d.firstMs}; enabled_ms=$enabledAt")
            if (lastAttemptAt < 0 || now-lastAttemptAt > 600) report("공 궤적 관측 중")
            return
        }
        if (d.pitchId == lastAttemptPitch || (lastAttemptAt >= 0 && now-lastAttemptAt < 500)) {
            cancel()
            return
        }
        if (d.crossed) {
            cancel()
            if (d.call == PitchForecastModel.Call.STRIKE && d.pitchId != lastCrossedPitch &&
                d.pitchId != lastAttemptPitch) {
                lastCrossedPitch = d.pitchId
                event("strike_seen_after_crossing", "타격 기준선 통과 후 스트라이크 확인", crossing = d.crossingMs)
                report("스트라이크 통과 · 사전 예측 늦음")
            }
            return
        }
        if (d.call != PitchForecastModel.Call.STRIKE) {
            cancel()
            diagnostic(if (d.call == PitchForecastModel.Call.BALL) "forecast_ball" else "forecast_uncertain",
                "crossing_x=${d.crossingX}; uncertainty=${d.xUncertainty}")
            report(if (d.call == PitchForecastModel.Call.BALL) "예상 볼 · 타격 안 함" else "경계구 · 판정 대기")
            return
        }
        val plan = SwingDeadline.plan(d, latency, now)
        val due = plan.dispatchMs
        when (SwingDeadline.decide(d, now, latency)) {
            SwingDeadline.Action.EXPIRED -> {
                cancel()
                // Distinguish a late trajectory prediction from loss of a frame.
                if (lastStatus != "타격 가능 시간 경과 · 이번 공 건너뜀") {
                    event("late_skip", "capture_to_decision_ms=${now-t}; eta_ms=${d.etaMs.toInt()}; response_ms=$latency",
                        due, d.crossingMs, now-due)
                }
                report("타격 가능 시간 경과 · 이번 공 건너뜀")
                return
            }
            SwingDeadline.Action.NO_STRIKE -> { cancel(); return }
            SwingDeadline.Action.FIRE -> {
                main.removeCallbacks(fire)
                scheduledAt = -1
                decision = d
                rawDecision = raw
                dispatch()
                return
            }
            SwingDeadline.Action.WAIT -> {
                decision = d
                rawDecision = raw
                if (lastScheduledPitch != d.pitchId) {
                    lastScheduledPitch = d.pitchId
                    event("strike_scheduled", "eta_ms=${d.etaMs.toInt()}; input_delay_ms=${plan.inputDelayMs}; frame_age_ms=${plan.frameAgeMs}", due, d.crossingMs)
                }
                if (scheduledAt < 0 || kotlin.math.abs(scheduledAt-due) >= 4) {
                    main.removeCallbacks(fire)
                    scheduledAt = due
                    main.postDelayed(fire, (due-now).coerceAtLeast(0))
                }
                report("예상 스트라이크 · 타격 예약")
            }
        }
    }

    private fun contactTarget(): Double {
        val top = (height * DetectionRegion.TOP + 99) / 100
        val bottom = height * DetectionRegion.BOTTOM / 100
        return (height * targetY - top) * 275.0 / (bottom - top).coerceAtLeast(1)
    }
    private fun scheduleContact(now: Long) {
        val plan = contactPlanner.plan(now, contactTarget(), latency)
        if (plan == null) { cancelContact(); return }
        if (plan.dispatchMs <= now) {
            cancelContact()
            dispatchContact()
            return
        }
        if (lastContactScheduled != plan.pitchId) {
            lastContactScheduled = plan.pitchId
            event("contact_scheduled", "input_delay_ms=${plan.inputDelayMs}", plan.dispatchMs, plan.crossingMs)
        }
        if (contactScheduledAt < 0 || kotlin.math.abs(contactScheduledAt-plan.dispatchMs) >= 4) {
            main.removeCallbacks(contactFire)
            contactScheduledAt = plan.dispatchMs
            main.postDelayed(contactFire, (plan.dispatchMs-now).coerceAtLeast(0))
        }
        report("공 감지 · 스윙 예약")
    }
    private fun dispatchContact() {
        contactScheduledAt = -1
        if (!enabled || closed || !contactFirst) return
        val now = SystemClock.elapsedRealtime()
        val plan = contactPlanner.plan(now, contactTarget(), latency) ?: return
        if (plan.dispatchMs > now) { scheduleContact(now); return }
        if (lastAttemptAt >= 0 && now-lastAttemptAt < 500) return
        val pkg = prefs.getString("package", null)
        val service = AutoSwingAccessibilityService.instance
        if (pkg == null || service == null || service.foregroundPackage != pkg) {
            setEnabled(false); report("대상 게임 확인 실패"); return
        }
        val x = prefs.getFloat("x", 0f) * width
        val y = prefs.getFloat("y", 0f) * height
        contactPlanner.markAttempt(plan.pitchId)
        lastAttemptAt = now
        cancelContact()
        val accepted = service.performSwingTap(x, y, pkg) { state, duration ->
            if (!closed) {
                event("gesture_$state", "gesture_duration_ms=$duration", plan.dispatchMs, plan.crossingMs)
                report(if (state == "completed") "터치 전달 완료" else "터치 취소")
            }
        }
        if (accepted) { lastDispatchAt = now; rated = false }
        event(if (accepted) "contact_dispatch" else "contact_rejected",
            "frame_age_ms=${now-plan.observedMs}; input_delay_ms=${plan.inputDelayMs}; immediate=${plan.immediateFallback}",
            plan.dispatchMs, plan.crossingMs)
        report(if (accepted) "타격 터치 전송 · 공 감지 우선" else "터치 전송 실패")
    }
    private fun dispatch() {
        scheduledAt = -1
        val d = decision ?: return
        val now = SystemClock.elapsedRealtime()
        if (strikePolicy.evaluate(rawDecision, latestGuess, now) != PitchForecastModel.Call.STRIKE) {
            cancel(); report("스트라이크 근거 변경 · 타격 취소"); return
        }
        if (!enabled || closed || d.pitchId == lastAttemptPitch ||
            (lastAttemptAt >= 0 && now-lastAttemptAt < 500)) {
            cancel(); return
        }
        val plan = SwingDeadline.plan(d, latency, now)
        val due = plan.dispatchMs
        when (SwingDeadline.decide(d, now, latency)) {
            SwingDeadline.Action.WAIT -> {
                scheduledAt = due
                main.postDelayed(fire, (due-now).coerceAtLeast(0))
                return
            }
            SwingDeadline.Action.EXPIRED -> {
                cancel()
                event("expired_before_dispatch", "observation_age_ms=${now-d.observedAtMs}", due, d.crossingMs, now-due)
                report("관측 만료 · 타격 생략")
                return
            }
            SwingDeadline.Action.NO_STRIKE -> { cancel(); return }
            SwingDeadline.Action.FIRE -> Unit
        }
        val pkg = prefs.getString("package", null)
        val service = AutoSwingAccessibilityService.instance
        if (pkg == null || service == null || service.foregroundPackage != pkg) {
            cancel(); report("대상 게임 확인 실패"); return
        }
        val x = prefs.getFloat("x", 0f) * width
        val y = prefs.getFloat("y", 0f) * height
        // Never send more than one attempt for the same pitch, even if the gesture is rejected.
        lastAttemptPitch = d.pitchId
        lastAttemptAt = now
        cancel()
        val accepted = service.performSwingTap(x, y, pkg) { state, duration ->
            if (!closed) {
                event("gesture_$state", "gesture_duration_ms=$duration", due, d.crossingMs)
                report(if (state == "completed") "터치 전달 완료" else "터치 취소")
            }
        }
        if (accepted) { lastDispatchAt = now; rated = false }
        event(if (accepted) "dispatch" else "rejected",
            "frame_age_ms=${plan.frameAgeMs}; input_delay_ms=${plan.inputDelayMs}; crossing_x=${d.crossingX}; uncertainty=${d.xUncertainty}",
            due, d.crossingMs, now-due)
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

