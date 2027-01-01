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
    private val strikePolicy = StrikeDecisionPolicy(try {
        context.assets.open("strike_calibration.properties").use { ProbabilityCalibration.load(it) }
    } catch (_: Exception) { null })
    private var lastCalibrationSamplePitch = -1L
    private val crossingStabilizer = CrossingStabilizer()
    private val deadlineStabilizer = DeadlineAwareStabilizer()
    private val timingMode = context.getSharedPreferences("timing_engine", Context.MODE_PRIVATE).let {
        it.getInt("timing_mode", if (it.getBoolean("adaptive_v19", true)) 20 else 18)
    }
    private var pendingReleaseId = -1L
    private var rawDecision: PitchForecastModel.Forecast? = null
    private var enabled = false
    val isEnabled: Boolean get() = enabled
    private var enabledAt = 0L
    private var targetY = 0.60f
    private var latency = 70L
    private val schedulerLead = SchedulerLead()
    private val learning = SwingTimingModel.AdaptiveResponse().apply {
        for (i in 0..2) load(i, prefs.getInt("offset_$i",0), prefs.getInt("count_$i",0))
    }
    data class FeedbackTicket(val pitch:Long, val sent:Long, val crossing:Long, val speed:Double, val learnable:Boolean)
    @Volatile var feedbackTicket: FeedbackTicket? = null
        private set
    private fun timingSpeed(f: PitchForecastModel.Forecast?): Double =
        f?.let { (it.velocityY + it.accelerationY*it.etaMs).coerceIn(.05,3.5) } ?: .5
    private fun timingBudget(f: PitchForecastModel.Forecast? = decision): Long =
        (learning.effective(latency, timingSpeed(f)) + schedulerLead.milliseconds()).coerceAtMost(150L)
    fun resetLearning() {
        learning.reset()
        val edit=prefs.edit()
        for(i in 0..2) edit.remove("offset_$i").remove("count_$i")
        edit.apply()
        feedbackTicket=null; rated=true
    }
    private var decision: PitchForecastModel.Forecast? = null
    private var latestGuess: GameGuessHitDetector.Reading? = null
    private var loggedGuessFirst = -1L
    private var loggedGuessCall: PitchForecastModel.Call? = null
    private var scheduledAt = -1L
    private var lastAttemptPitch = -1L
    private var lastAttemptAt = -1L
    private var rated = true
    private var lastStatus = ""
    private var lastScheduledPitch = -1L
    private var lastCrossedPitch = -1L
    private val diagnosticTimes = HashMap<String, Long>()
    private var closed = false
    private val fire = Runnable {
        val scheduled = scheduledAt
        val wake = SystemClock.elapsedRealtime()
        dispatch()
        // Learn only after this dispatch has used the previous estimate.
        schedulerLead.observe(scheduled, wake)
    }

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
        if (prefs.getString("package",null)!=pkg) resetLearning()
        prefs.edit().putFloat("x", x.coerceIn(0f, 1f)).putFloat("y", y.coerceIn(0f, 1f))
            .putString("package", pkg).apply()
    }
    fun setEnabled(value: Boolean): Boolean {
        cancel()
        enabled = false
        feedbackTicket=null; rated=true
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
        schedulerLead.reset()
        enabledAt = SystemClock.elapsedRealtime()
        enabled = true
        event("armed", "v20.0 timing_mode=$timingMode; response_ms=$latency")
        report("자동 타격 대기")
        return true
    }
    fun configure(y: Float, delay: Long) {
        targetY = y.coerceIn(0.50f, 0.62f)
        latency = delay.coerceIn(0, 150)
        cancel()
        if (enabled) { enabledAt = SystemClock.elapsedRealtime(); report("설정 변경 · 대기") }
    }
    fun feedback(value: Int, automatic: Boolean = false, ticket: FeedbackTicket? = feedbackTicket): Boolean {
        val now = SystemClock.elapsedRealtime()
        val current = feedbackTicket ?: return false
        if (ticket != current || rated || now-current.sent < (if(automatic) 250L else 700L) ||
            now-current.sent > (if(automatic) 2500L else 12000L)) return false
        rated = true
        feedbackTicket=null
        val label=when { value < 0 -> "early"; value > 0 -> "late"; else -> "on_time" }
        if (current.learnable) {
            learning.rate(latency,current.speed,value)
            val edit=prefs.edit()
            for(i in 0..2) edit.putInt("offset_$i",learning.offset(i)).putInt("count_$i",learning.count(i))
            edit.apply()
        }
        val effective=learning.effective(latency,current.speed)
        event(if(automatic) "auto_feedback" else "user_feedback",
            "$label; pitch=${current.pitch}; bucket=${SwingTimingModel.AdaptiveResponse.bucket(current.speed)}; learned=${current.learnable}; effective_ms=$effective")
        report(if(current.learnable) "타격 피드백 반영 · ${effective}ms" else "타격 결과 기록 · 불확실한 궤적은 학습 제외")
        // Replan a currently pending pitch with the new correction, if any.
        if(decision!=null) { main.removeCallbacks(fire); dispatch() }
        return true
    }
    private fun cancel(reason: String? = null) {
        val previous = decision
        if (reason != null && previous != null) {
            event("reservation_cancelled", "reason=$reason; pitch_id=${previous.pitchId}; release_id=$pendingReleaseId",
                scheduledAt, previous.crossingMs)
        }
        crossingStabilizer.reset()
        deadlineStabilizer.reset()
        main.removeCallbacks(fire)
        scheduledAt = -1
        decision = null
        rawDecision = null
        pendingReleaseId = -1L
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
            strikePolicy.evaluate(pendingRaw, latestGuess, now) != PitchForecastModel.Call.STRIKE) cancel("strike_evidence_expired_or_changed")
        val pkg = prefs.getString("package", null)
        if (pkg == null || AutoSwingAccessibilityService.instance?.foregroundPackage != pkg) {
            setEnabled(false); report("대상 게임 변경 · 자동 타격 해제"); return
        }
        if (blocked) {
            cancel("scene_blocked")
            strikePolicy.reset()
            diagnostic("scene_blocked", "camera_or_scene_changed")
            return
        }
        if (t > now || now-t > PitchForecastModel.MAX_FRAME_AGE_MS) {
            diagnostic("stale_frame", "capture_to_decision_ms=${now-t}")
            if (!SwingDeadline.canBridgeMissing(decision, now, timingBudget(), false)) cancel("stale_frame")
            return
        }
        if (hit == null || !hit.releaseTracked) {
            val pending = decision
            if (SwingDeadline.canBridgeMissing(pending, now, timingBudget(), false)) {
                // Keep the last measured strike reservation across a short miss.
                // dispatch() rechecks freshness, package and deadline.
                if (SwingDeadline.decide(pending, now, timingBudget()) == SwingDeadline.Action.FIRE) {
                    main.removeCallbacks(fire)
                    dispatch()
                }
            } else {
                cancel("detection_missing")
                diagnostic("no_detection", "capture_to_decision_ms=${now-t}")
            }
            return
        }
        if (hit.isPredicted) { cancel("predicted_only"); return }
        if (decision != null && hit.releaseTrackId > 0 && hit.releaseTrackId != pendingReleaseId) cancel("release_changed")
        val raw = hit.forecast
        if (raw != null) event("timing_forecast",
            "pitch_id=${raw.pitchId}; samples=${raw.samples}; call=${raw.call}; capture_to_decision_ms=${now-t}; eta_ms=${raw.etaMs.toInt()}; x_uncertainty=${raw.xUncertainty}",
            crossing = raw.crossingMs)
        if (raw != null && !raw.crossed && raw.etaMs in 65.0..95.0 &&
            raw.pitchId != lastCalibrationSamplePitch && raw.rawStrikeProbability.isFinite()) {
            lastCalibrationSamplePitch = raw.pitchId
            event("calibration_sample", "pitch_id=${raw.pitchId} raw_probability=${raw.rawStrikeProbability} eta_ms=${raw.etaMs}")
        }
        if(raw==null && hit.releaseTrackId>0 && hit.releaseTrackId==pendingReleaseId) {
            val pending=decision
            val current=hit.observations.lastOrNull()
            val previous=pending?.let { f -> hit.observations.find { it.timeMs==f.observedAtMs } }
            if(pending!=null && current!=null && previous!=null &&
                SwingDeadline.canBridgeMeasured(pending,now,timingBudget(pending),current.timeMs,
                    current.roiX.toDouble(),current.roiY.toDouble(),previous.roiX.toDouble(),previous.roiY.toDouble())){
                if(SwingDeadline.decide(pending,now,timingBudget(pending))==SwingDeadline.Action.FIRE){
                    main.removeCallbacks(fire);dispatch()
                }
                return
            }
        }
        val call = strikePolicy.evaluate(raw, latestGuess, now)
        val candidate = raw?.withCall(call)
        // Predictions are computed on the vision thread from every measured frame.
        if (candidate == null || candidate.firstMs < enabledAt) {
            cancel("forecast_missing_or_before_arm")
            if (candidate == null) diagnostic("no_forecast", "score=${hit.confidence}; frame_age_ms=${now-t}")
            else diagnostic("forecast_not_ready", "first_ms=${candidate.firstMs}; enabled_ms=$enabledAt")
            if (lastAttemptAt < 0 || now-lastAttemptAt > 600) report("공 궤적 관측 중")
            return
        }
        if (candidate.pitchId == lastAttemptPitch || (lastAttemptAt >= 0 && now-lastAttemptAt < 500)) {
            cancel("already_attempted_or_cooldown")
            return
        }
        if (candidate.crossed) {
            val d = candidate
            cancel("crossing_observed")
            if (d.call == PitchForecastModel.Call.STRIKE && d.pitchId != lastCrossedPitch &&
                d.pitchId != lastAttemptPitch) {
                lastCrossedPitch = d.pitchId
                event("strike_seen_after_crossing", "타격 기준선 통과 후 스트라이크 확인", crossing = d.crossingMs)
                report("스트라이크 통과 · 사전 예측 늦음")
            }
            return
        }
        if (candidate.call != PitchForecastModel.Call.STRIKE) {
            cancel("not_strike")
            diagnostic(if (candidate.call == PitchForecastModel.Call.BALL) "forecast_ball" else "forecast_uncertain",
                "crossing_x=${candidate.crossingX}; uncertainty=${candidate.xUncertainty}")
            report(if (candidate.call == PitchForecastModel.Call.BALL) "예상 볼 · 타격 안 함" else "경계구 · 판정 대기")
            return
        }
        val update = if (timingMode >= 20)
            deadlineStabilizer.update(candidate, hit.releaseTrackId, now, timingBudget(candidate))
        else crossingStabilizer.update(candidate, hit.releaseTrackId, now, timingBudget(candidate))
        val d = update.forecast
        if (d == null) { cancel("crossing_unusable"); return }
        if (update.reason == "outlier_held" || update.reason == "confirmed_shift") {
            diagnostic("crossing_" + update.reason,
                "pitch_id=${d.pitchId}; raw_crossing_ms=${candidate.crossingMs}; used_crossing_ms=${d.crossingMs}",
                crossing = d.crossingMs)
        }
        val plan = SwingDeadline.plan(d, timingBudget(d), now)
        val due = plan.dispatchMs
        when (SwingDeadline.decide(d, now, timingBudget(d))) {
            SwingDeadline.Action.EXPIRED -> {
                cancel("deadline_expired")
                // Distinguish a late trajectory prediction from loss of a frame.
                if (lastStatus != "타격 가능 시간 경과 · 이번 공 건너뜀") {
                    event("late_skip", "capture_to_decision_ms=${now-t}; eta_ms=${d.etaMs.toInt()}; response_ms=$latency",
                        due, d.crossingMs, now-due)
                }
                report("타격 가능 시간 경과 · 이번 공 건너뜀")
                return
            }
            SwingDeadline.Action.NO_STRIKE -> { cancel("no_strike"); return }
            SwingDeadline.Action.FIRE -> {
                main.removeCallbacks(fire)
                scheduledAt = -1
                decision = d
                rawDecision = raw
                pendingReleaseId = hit.releaseTrackId
                dispatch()
                return
            }
            SwingDeadline.Action.WAIT -> {
                decision = d
                rawDecision = raw
                pendingReleaseId = hit.releaseTrackId
                if (lastScheduledPitch != d.pitchId) {
                    lastScheduledPitch = d.pitchId
                    event("strike_scheduled", "eta_ms=${d.etaMs.toInt()}; input_delay_ms=${learning.effective(latency,timingSpeed(d))}; scheduler_lead_ms=${schedulerLead.milliseconds()}; frame_age_ms=${plan.frameAgeMs}", due, d.crossingMs)
                }
                if (scheduledAt < 0 || kotlin.math.abs(scheduledAt-due) >= 4) {
                    main.removeCallbacks(fire)
                    scheduledAt = due
                    main.postDelayed(fire, (due-SystemClock.elapsedRealtime()).coerceAtLeast(0))
                }
                report("예상 스트라이크 · 타격 예약")
            }
        }
    }

    private fun dispatch() {
        scheduledAt = -1
        val d = decision ?: return
        val now = SystemClock.elapsedRealtime()
        if (strikePolicy.evaluate(rawDecision, latestGuess, now) != PitchForecastModel.Call.STRIKE) {
            cancel("dispatch_evidence_changed"); report("스트라이크 근거 변경 · 타격 취소"); return
        }
        if (!enabled || closed || d.pitchId == lastAttemptPitch ||
            (lastAttemptAt >= 0 && now-lastAttemptAt < 500)) {
            cancel(); return
        }
        val plan = SwingDeadline.plan(d, timingBudget(d), now)
        val due = plan.dispatchMs
        when (SwingDeadline.decide(d, now, timingBudget(d))) {
            SwingDeadline.Action.WAIT -> {
                scheduledAt = due
                main.postDelayed(fire, (due-SystemClock.elapsedRealtime()).coerceAtLeast(0))
                return
            }
            SwingDeadline.Action.EXPIRED -> {
                cancel("expired_before_dispatch")
                event("expired_before_dispatch", "observation_age_ms=${now-d.observedAtMs}", due, d.crossingMs, now-due)
                report("관측 만료 · 타격 생략")
                return
            }
            SwingDeadline.Action.NO_STRIKE -> { cancel("no_strike"); return }
            SwingDeadline.Action.FIRE -> Unit
        }
        val pkg = prefs.getString("package", null)
        val service = AutoSwingAccessibilityService.instance
        if (pkg == null || service == null || service.foregroundPackage != pkg) {
            cancel("target_package_changed"); report("대상 게임 확인 실패"); return
        }
        val x = prefs.getFloat("x", 0f) * width
        val y = prefs.getFloat("y", 0f) * height
        // Never send more than one attempt for the same pitch, even if the gesture is rejected.
        lastAttemptPitch = d.pitchId
        lastAttemptAt = now
        cancel()
        val dispatchStart = SystemClock.elapsedRealtime()
        if (SwingDeadline.decide(d, dispatchStart, timingBudget(d)) != SwingDeadline.Action.FIRE) {
            event("expired_at_input", "dispatch_start_ms=$dispatchStart", due, d.crossingMs, dispatchStart-due)
            return
        }
        event("input_attempt", "pitch_id=${d.pitchId}; dispatch_start_ms=$dispatchStart; frame_age_ms=${dispatchStart-d.observedAtMs}",
            due, d.crossingMs, dispatchStart-due)
        val tapResult = service.performSwingTap(x, y, pkg) { state, duration ->
            if (!closed) {
                if (state != "completed" && feedbackTicket?.pitch == d.pitchId) { rated = true; feedbackTicket=null }
                event("gesture_$state", "pitch_id=${d.pitchId}; gesture_duration_ms=$duration", due, d.crossingMs)
                report(if (state == "completed") "터치 전달 완료" else "터치 취소")
            }
        }
        if (tapResult.accepted) {
            rated = false
            feedbackTicket=FeedbackTicket(d.pitchId,dispatchStart,d.crossingMs,timingSpeed(d),
                d.samples>=4 && d.residual<=4 && d.xUncertainty<=12 && dispatchStart-d.observedAtMs<=65 && dispatchStart-due<=12)
        }
        event(if (tapResult.accepted) "dispatch" else "rejected",
            "pitch_id=${d.pitchId}; result=${tapResult.reason}; dispatch_start_ms=$dispatchStart; frame_age_ms=${dispatchStart-d.observedAtMs}; input_delay_ms=${learning.effective(latency,timingSpeed(d))}; scheduler_lead_ms=${schedulerLead.milliseconds()}; timing_budget_ms=${plan.inputDelayMs}; crossing_x=${d.crossingX}; uncertainty=${d.xUncertainty}",
            due, d.crossingMs, dispatchStart-due)
        report(if (tapResult.accepted) "타격 터치 전송" else "터치 전송 실패 · ${tapResult.reason}")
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

