package com.example.linetracker

import android.content.Context
import android.os.Handler
import android.util.Log
import android.graphics.RectF
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.abs

data class ObservedBall(val timeMs: Long, val roiX: Float, val roiY: Float, val score: Double)

data class BallDetectionResult(
    val x: Float, val y: Float, val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float, val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean, val isPredicted: Boolean = false, val confidence: Double = 0.0,
    val observations: List<ObservedBall> = emptyList(),
    val forecast: PitchForecastModel.Forecast? = null,
    val guess: GameGuessHitDetector.Reading? = null,
    val early: PitchForecastModel.Preview? = null,
    val releaseTracked: Boolean = false,
    val streak: BallStreak.Shape? = null,
    val releaseTrackId: Long = -1L
)

class BallTrackerEngine(private val screenWidth: Int, private val screenHeight: Int,
    context: Context? = null, historyHandler: Handler? = null) {
    private val timingPreferences = context?.getSharedPreferences("timing_engine", Context.MODE_PRIVATE)
    private val timingMode = timingPreferences?.let {
        it.getInt("timing_mode", if (it.getBoolean("adaptive_v19", true)) 20 else 18)
    } ?: 18
    private val adaptiveTimingEnabled = timingMode >= 19
    private val deadlineTiming = DeadlineLearningEngine()
    private val crossingCalibration = CrossingErrorCalibration()
    private val ordinalTtc = OrdinalTtcModel()
    private var learnedProfile: Int? = null
    private fun ensureDeadlineProfile() {
        val profile = kotlin.math.round(swingTriggerYRatio * 1000).toInt()
        if (learnedProfile == profile) return
        saveDeadlineLearning()
        deadlineTiming.clearLearning()
        crossingCalibration.clear()
        ordinalTtc.clear()
        if (timingPreferences?.getInt("v20_profile", -1) == profile) {
            timingPreferences?.getString("v20_samples", null)?.let { deadlineTiming.restore(it) }
        }
        learnedProfile = profile
    }
    private fun saveDeadlineLearning() {
        val profile = learnedProfile ?: return
        if (deadlineTiming.trainingExamples() > 0) {
            timingPreferences?.edit()?.putInt("v20_profile", profile)
                ?.putString("v20_samples", deadlineTiming.snapshot())?.apply()
        }
    }
    fun clearDeadlineLearning() {
        deadlineTiming.clearLearning()
        crossingCalibration.clear()
        ordinalTtc.clear()
        learnedProfile = null
        timingPreferences?.edit()?.remove("v20_profile")?.remove("v20_samples")?.apply()
    }
    private val adaptiveTiming = AdaptiveTimingEngine()
    private var forest: ForestBallDetector? = if (context != null && historyHandler != null && screenWidth > screenHeight) {
        try { ForestBallDetector(context, historyHandler, adaptiveTimingEnabled, timingMode >= 22, timingMode == 24) }
        catch (e: Exception) { Log.e("LineTracker", "Forest model unavailable", e); CrashDiagnostics.recoverable("forest_init", e); null }
    } else null
    private var forestFailed = false
    private var consecutiveForestErrors = 0
    private val pitchForecast = PitchForecastModel()
    private var activeReleaseId = -1L
    var swingDetection: BallDetectionResult? = null
        private set
    private var cachedPreview: PitchForecastModel.Preview? = null
    private var previewAt = -1L
    val isForestActive: Boolean get() = forest != null && !forestFailed
    val trajectoryBlocked: Boolean get() = forestFailed || (forest?.isTrajectoryBlocked() ?: true)
    fun guessReading(now: Long): GameGuessHitDetector.Reading? = forest?.guessReading(now)
    val roiRatio = DetectionRegion.bounds()
    // The learned detector uses only a confirmed game outline for forecasts.
    @Volatile var detectedStrikeZone: RectF? = null
        private set
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)
    var swingTriggerYRatio = 0.60f
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    var candidateCount = 0
        private set
    val lastBlurNs: Long get() = forest?.lastBlurNs() ?: 0L
    val lastModelNs: Long get() = forest?.lastModelNs() ?: 0L

    private data class Sample(val t: Long, val x: Float, val y: Float, val r: Float, val quality: Double)
    private class Track(val points: MutableList<Sample>) {
        var misses = 0
        var confirmed = false
        var lastObservedAt: Long = points.last().t
        var swung = false
        fun last() = points.last()
        fun estimate(t: Long): Pair<Float, Float> {
            val b = last()
            val a = points.getOrNull(points.size - 2) ?: return b.x to b.y
            val dt = (b.t - a.t).coerceAtLeast(1).toFloat()
            val ahead = (t - b.t).coerceIn(0, 180).toFloat()
            return (b.x + (b.x - a.x) * ahead / dt) to (b.y + (b.y - a.y) * ahead / dt)
        }
    }
    private val tracks = mutableListOf<Track>()
    private var locked: Track? = null
    private var previous: Mat? = null
    private var lastRegion: Rect? = null
    private var sceneUntil = 0L
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960.0).coerceIn(0.5, 3.0)

    fun processFrame(rgbaFrame: Mat, timestampMs: Long): BallDetectionResult? {
        swingDetection = null
        if (forestFailed) return null
        val detector = forest
        if (detector != null) {
            try {
                val hit = detector.detect(rgbaFrame, screenWidth, screenHeight, timestampMs)
                consecutiveForestErrors = 0
                candidateCount = detector.candidateCount()
                sceneChanging = false
                // Exact ROI transform used by ForestBallDetector; do not move the measured ball.
                val left = (screenWidth * DetectionRegion.LEFT + 99) / 100
                val right = screenWidth * DetectionRegion.RIGHT / 100
                val top = (screenHeight * DetectionRegion.TOP + 99) / 100
                val bottom = screenHeight * DetectionRegion.BOTTOM / 100
                val rw = (right - left).toDouble()
                val rh = (bottom - top).toDouble()
                val zone = detector.strikeZone(timestampMs)
                detectedStrikeZone = zone?.let {
                    RectF(((left + it.left * rw / 152.0) / screenWidth).toFloat(),
                        ((top + it.top * rh / 275.0) / screenHeight).toFloat(),
                        ((left + it.right * rw / 152.0) / screenWidth).toFloat(),
                        ((top + it.bottom * rh / 275.0) / screenHeight).toFloat())
                }
                val timingTrack = detector.timingRelease()
                val timingLine = (screenHeight * swingTriggerYRatio - top) * 275.0 / rh
                if (adaptiveTimingEnabled) {
                    val temporal = detector.temporalRelease()
                    if (zone == null || detector.isTrajectoryBlocked()) {
                        adaptiveTiming.resetPitch()
                        deadlineTiming.resetPitch()
                        crossingCalibration.resetPitch()
                ordinalTtc.resetPitch()
                    } else if (temporal != null) {
                        val pts = temporal.points()
                        val target = timingLine.coerceIn(zone.top+3.0, zone.bottom-3.0)
                        val raw = if (timingMode >= 20) {
                            ensureDeadlineProfile()
                            val forecast = deadlineTiming.forecast(temporal,
                                zone.left.toDouble(), zone.right.toDouble(), zone.top.toDouble(), target)
                            val corrected = if (timingMode >= 21) crossingCalibration.update(temporal, forecast,
                                zone.left.toDouble(), zone.right.toDouble(), target, 1) else forecast
                            val guarded = PitchEvidenceGuard.apply(corrected, temporal, 2)
                            if (timingMode == 23) ordinalTtc.update(temporal, guarded, target) else guarded
                        } else adaptiveTiming.forecast(temporal, zone.left.toDouble(), zone.right.toDouble(),
                            zone.top.toDouble(), target)
                        val last = pts.last()
                        // Independent timing path; no estimated centers are drawn on screen.
                        swingDetection = BallDetectionResult(
                            (left+last.x*rw/152.0).toFloat(), (top+last.y*rh/275.0).toFloat(), 0f,
                            raw?.call == PitchForecastModel.Call.STRIKE, 0f, 0f, false,
                            confidence=last.score, observations=pts.map {
                                ObservedBall(it.time,it.x.toFloat(),it.y.toFloat(),it.score)
                            }, forecast=raw, guess=detector.guessReading(timestampMs),
                            releaseTracked=true, releaseTrackId=temporal.id)
                    }
                } else if (zone != null && timingTrack != null && !detector.isTrajectoryBlocked()) {
                    val pts = timingTrack.points
                    val target = timingLine.coerceIn(zone.top+3.0, zone.bottom-3.0)
                    val raw = EarlyArrivalModel.estimate(timingTrack.id, pts,
                        zone.left.toDouble(), zone.right.toDouble(), zone.top.toDouble(),
                        target, detector.timingShape())
                    val last = pts.last()
                    // This is passed only to the scheduler, never to the overlay.
                    swingDetection = BallDetectionResult(
                        (left+last.x*rw/152.0).toFloat(), (top+last.y*rh/275.0).toFloat(), 0f,
                        raw?.call == PitchForecastModel.Call.STRIKE, 0f, 0f, false,
                        confidence=last.score, observations=pts.map {
                            ObservedBall(it.time,it.x.toFloat(),it.y.toFloat(),it.score)
                        }, forecast=raw, guess=detector.guessReading(timestampMs),
                        releaseTracked=true, streak=detector.timingShape(), releaseTrackId=timingTrack.id)
                }
                if (hit == null) {
                    if (detector.isTrajectoryBlocked() || zone == null) {
                        pitchForecast.reset()
                        activeReleaseId = -1
                    } else pitchForecast.missing(timestampMs)
                    return null
                }
                val requestedLine = (screenHeight * swingTriggerYRatio - top) * 275.0 / rh
                // The nominal screen line is a calibration reference, not a
                // universal plate plane. If it falls outside the detected box,
                // use the nearest interior line rather than disabling forecasts.
                val line = if(zone!=null) requestedLine.coerceIn(zone.top+3.0,zone.bottom-3.0) else requestedLine
                if (hit.releaseId > 0 && hit.releaseId != activeReleaseId) {
                    pitchForecast.reset()
                    activeReleaseId = hit.releaseId
                    cachedPreview = null
                    previewAt = -1L
                }
                var forecast: PitchForecastModel.Forecast? = null
                var early: PitchForecastModel.Preview? = null
                if (hit.releaseId <= 0) {
                    // Tentative positions are display-only. Preserve a short
                    // gap in the last confirmed trajectory without adding them.
                    pitchForecast.missing(timestampMs)
                    cachedPreview = null
                    previewAt = -1L
                } else if (zone != null && line >= zone.top && line <= zone.bottom) {
                    // Seed with the measured release track once acquired. Repeated timestamps
                    // are ignored by the model, so each measured frame is used only once.
                    for (i in hit.observedTimes.indices) {
                        if (hit.observedTimes[i] <= pitchForecast.latestObservedMs()) continue
                        forecast = pitchForecast.observe(hit.observedTimes[i], hit.observedX[i].toDouble(),
                            hit.observedY[i].toDouble(), hit.observedScores[i],
                            zone.left.toDouble(), zone.right.toDouble(), line,
                            if (i == hit.observedTimes.lastIndex) hit.shape else null)
                    }
                    if (forecast == null && hit.releaseId > 0) {
                        forecast = pitchForecast.earlyFallback(hit.observedTimes.last(),
                            zone.left.toDouble(), zone.right.toDouble(), line)
                    }
                    // The advisory text does not drive input. Refresh it at most
                    // every 40 ms while keeping the full forecast per frame.
                    if (previewAt < 0 || timestampMs - previewAt >= 40) {
                        cachedPreview = pitchForecast.preview(timestampMs, zone.left.toDouble(), zone.right.toDouble(), line)
                        previewAt = timestampMs
                    }
                    early = cachedPreview?.takeIf { timestampMs >= it.observedAtMs &&
                        timestampMs - it.observedAtMs <= 40 }
                } else {
                    pitchForecast.reset()
                    activeReleaseId = -1
                }
                if (!adaptiveTimingEnabled && timingTrack != null && swingDetection?.releaseTrackId == hit.releaseId) {
                    swingDetection = swingDetection?.copy(forecast = EarlyArrivalModel.select(
                        swingDetection?.forecast, forecast, hit.releaseId, timingTrack.points))
                }
                val impactX = forecast?.let { (left + it.crossingX * rw / 152.0).toFloat() } ?: hit.x
                val impactY = forecast?.let { (top + it.targetY * rh / 275.0).toFloat() } ?: hit.y
                return BallDetectionResult(hit.x, hit.y, hit.radius,
                    forecast?.call == PitchForecastModel.Call.STRIKE,
                    impactX, impactY, false, false, hit.score,
                    hit.observedTimes.indices.map { i ->
                        ObservedBall(hit.observedTimes[i], hit.observedX[i], hit.observedY[i], hit.observedScores[i])
                    }, forecast, detector.guessReading(timestampMs), early, hit.releaseId > 0, hit.shape, hit.releaseId)
            } catch (e: Exception) {
                Log.e("LineTracker", "Forest inference failed", e)
                swingDetection = null
                adaptiveTiming.resetPitch()
                deadlineTiming.resetPitch()
                crossingCalibration.resetPitch()
                ordinalTtc.resetPitch()
                CrashDiagnostics.recoverable("forest_inference", e)
                pitchForecast.reset()
                detectedStrikeZone = null
                consecutiveForestErrors++
                try { detector.reset() }
                catch (resetError: Exception) {
                    CrashDiagnostics.recoverable("forest_reset", resetError)
                    forestFailed = true
                }
                if (consecutiveForestErrors >= 3) forestFailed = true
                candidateCount = 0
                return null
            }
        }
        val left = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * roiRatio.width()).toInt().coerceIn(1, screenWidth - left)
        val height = (screenHeight * roiRatio.height()).toInt().coerceIn(1, screenHeight - top)
        val region = Rect(left, top, width, height)
        if (left + width > rgbaFrame.cols() || top + height > rgbaFrame.rows()) return null
        val roi = Mat(rgbaFrame, region)
        val gray = Mat()
        val diff = Mat()
        val motion = Mat()
        val rgb = Mat()
        val hsv = Mat()
        val white = Mat()
        val mask = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        candidateCount = 0
        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), 0.0)
            val old = previous
            if (old == null || lastRegion != region || old.rows() != gray.rows() || old.cols() != gray.cols()) {
                reset()
                previous = gray.clone()
                lastRegion = region
                return null
            }
            Core.absdiff(gray, old, diff)
            gray.copyTo(old)
            Imgproc.threshold(diff, motion, 16.0, 255.0, Imgproc.THRESH_BINARY)
            val changed = Core.countNonZero(motion).toDouble() / (width.toDouble() * height)
            if (changed > 0.70 || Core.mean(diff).`val`[0] > 55.0) {
                tracks.clear()
                locked = null
                sceneUntil = timestampMs + 140
            }
            sceneChanging = timestampMs < sceneUntil
            if (sceneChanging) return null

            Imgproc.dilate(motion, motion, kernel)
            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 155.0), Scalar(180.0, 105.0, 255.0), white)
            Core.bitwise_and(motion, white, mask)
            // Preserve white ball candidates around established track predictions.
            for (track in tracks) {
                if (timestampMs - track.last().t > 160 || !track.confirmed) continue
                val (px, py) = track.estimate(timestampMs)
                val cx = (px - left).toInt()
                val cy = (py - top).toInt()
                if (cx !in 0 until width || cy !in 0 until height) continue
                val radius = (track.last().r * 2f + 7f * scale.toFloat()).toInt().coerceIn(5, 32)
                val x0 = (cx - radius).coerceAtLeast(0)
                val y0 = (cy - radius).coerceAtLeast(0)
                val x1 = (cx + radius + 1).coerceAtMost(width)
                val y1 = (cy + radius + 1).coerceAtMost(height)
                val patch = Rect(x0, y0, x1 - x0, y1 - y0)
                val localWhite = Mat(white, patch)
                val localMask = Mat(mask, patch)
                try { Core.bitwise_or(localMask, localWhite, localMask) }
                finally { localWhite.release(); localMask.release() }
            }
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val candidates = ArrayList<Sample>()
            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area < 3 * scale * scale || area > 260 * scale * scale) continue
                val box = Imgproc.boundingRect(contour)
                val aspect = maxOf(box.width, box.height).toDouble() / minOf(box.width, box.height).coerceAtLeast(1)
                if (aspect > 2.2) continue
                val points = MatOfPoint2f(*contour.toArray())
                try {
                    val perimeter = Imgproc.arcLength(points, true)
                    if (perimeter <= 0) continue
                    val roundness = 4 * PI * area / (perimeter * perimeter)
                    if (roundness < 0.38) continue
                    val center = Point()
                    val radius = FloatArray(1)
                    Imgproc.minEnclosingCircle(points, center, radius)
                    // Compare the candidate with its immediate surroundings to reject uniform uniforms.
                    val pad = maxOf(2, (radius[0] * 1.5f).toInt())
                    val x0 = (box.x - pad).coerceAtLeast(0)
                    val y0 = (box.y - pad).coerceAtLeast(0)
                    val x1 = (box.x + box.width + pad).coerceAtMost(width)
                    val y1 = (box.y + box.height + pad).coerceAtMost(height)
                    val surround = Mat(gray, Rect(x0, y0, x1 - x0, y1 - y0))
                    val core = Mat(gray, box)
                    val contrast = try { Core.mean(core).`val`[0] - Core.mean(surround).`val`[0] }
                        finally { core.release(); surround.release() }
                    if (contrast < 4.0) continue
                    candidates.add(Sample(timestampMs, left + center.x.toFloat(), top + center.y.toFloat(),
                        radius[0], roundness + minOf(contrast / 80.0, 1.0)))
                } finally { points.release() }
            }
            candidateCount = candidates.size
            return associate(candidates.sortedByDescending { it.quality }.take(24), timestampMs, region)
        } finally {
            contours.forEach { it.release() }
            roi.release(); gray.release(); diff.release(); motion.release(); rgb.release()
            hsv.release(); white.release(); mask.release(); hierarchy.release()
        }
    }

    private fun associate(candidates: List<Sample>, now: Long, region: Rect): BallDetectionResult? {
        tracks.removeAll { now - it.lastObservedAt > (if (it.confirmed) 180 else 85) || it.misses > (if (it.confirmed) 6 else 2) }
        val unused = candidates.toMutableList()
        // Give established tracks first access to nearby observations.
        val ordered = tracks.sortedWith(compareByDescending<Track> { it.confirmed }.thenByDescending { it.points.size })
        for (track in ordered) {
            val last = track.last()
            val dt = (now - last.t).coerceAtLeast(1).toDouble()
            val (px, py) = track.estimate(now)
            val gate = (if (track.points.size < 2) 42.0 else 12.0 + 0.75 * dt) * scale
            val match = unused.filter {
                it.y >= last.y - 8 * scale && it.r >= last.r * 0.55f && it.r <= last.r * 2.5f &&
                    hypot((it.x - px).toDouble(), (it.y - py).toDouble()) <= gate
            }.minByOrNull {
                hypot((it.x - px).toDouble(), (it.y - py).toDouble()) - 2 * it.quality
            }
            if (match == null) { track.misses++; continue }
            unused.remove(match)
            track.misses = 0
            track.lastObservedAt = now
            track.points.add(match)
            while (track.points.size > 6) track.points.removeAt(0)
            track.confirmed = track.confirmed || coherent(track.points)
        }
        for (sample in unused.take((8 - tracks.size).coerceAtLeast(0))) {
            tracks.add(Track(mutableListOf(sample)))
        }
        if (locked !in tracks || locked?.confirmed != true) locked = null
        if (locked == null) {
            locked = tracks.filter { it.confirmed && it.misses == 0 }
                .maxByOrNull { it.points.size * 3.0 + it.points.last().quality }
        }
        val best = locked
        if (best != null && best.misses == 0) return result(best, false)
        val gap = best?.takeIf { it.misses > 0 && now - it.lastObservedAt in 0..150 }
        if (gap != null) {
            val (x, y) = gap.estimate(now)
            if (region.contains(Point(x.toDouble(), y.toDouble()))) {
                return BallDetectionResult(x, y, gap.last().r, false, x, y, false, true)
            }
        }
        return null
    }

    private fun coherent(p: List<Sample>): Boolean {
        // Require a sustained, time-consistent path before showing a ball.
        if (p.size < 3) return false
        val window = p.takeLast(4)
        val first = window.first()
        val last = window.last()
        val duration = (last.t - first.t).toDouble()
        val minTravel = maxOf(6 * scale, screenHeight * roiRatio.height() * 0.035)
        if (duration < 20 || duration > 180 || last.y - first.y < minTravel) return false
        val vx = (last.x - first.x) / duration
        val vy = (last.y - first.y) / duration
        var error = 0.0
        for (i in 1 until window.size) {
            val a = window[i - 1]
            val b = window[i]
            if (b.t <= a.t || b.y < a.y - 2 * scale) return false
            val elapsed = (b.t - first.t).toDouble()
            error = maxOf(error, hypot(b.x - (first.x + vx * elapsed), b.y - (first.y + vy * elapsed)))
        }
        if (last.r < first.r * 0.65f || last.r > first.r * 2.5f) return false
        return error <= maxOf(5 * scale, last.r * 1.5)
    }

    private fun result(track: Track, predicted: Boolean): BallDetectionResult {
        val first = track.points.first()
        val last = track.last()
        val dt = (last.t - first.t).coerceAtLeast(1).toFloat()
        val vx = (last.x - first.x) / dt
        val vy = (last.y - first.y) / dt
        val zoneLeft = screenWidth * strikeZoneRatio.left
        val zoneRight = screenWidth * strikeZoneRatio.right
        val zoneTop = screenHeight * strikeZoneRatio.top
        val zoneBottom = screenHeight * strikeZoneRatio.bottom
        val margin = last.r * 0.6f
        val aheadMs = latencyOffsetMs.coerceIn(0L, 120L).toFloat()
        val futureX = last.x + vx * aheadMs
        val futureY = last.y + vy * aheadMs
        val currentInside = last.x + margin >= zoneLeft && last.x - margin <= zoneRight &&
            last.y + margin >= zoneTop && last.y - margin <= zoneBottom
        val futureInside = futureX + margin >= zoneLeft && futureX - margin <= zoneRight &&
            futureY + margin >= zoneTop && futureY - margin <= zoneBottom
        val crossing = vy > 0.03f && last.y <= zoneBottom + margin &&
            futureY >= zoneTop - margin && futureX + margin >= zoneLeft &&
            futureX - margin <= zoneRight
        val strike = currentInside || futureInside || crossing
        val trigger = !predicted && !track.swung && strike &&
            (currentInside || (crossing && futureY >= zoneTop))
        if (trigger) track.swung = true
        return BallDetectionResult(last.x, last.y, last.r, strike, futureX, futureY, trigger, predicted)
    }

    fun reset() {
        saveDeadlineLearning()
        crossingCalibration.resetPitch()
        ordinalTtc.resetPitch()
        deadlineTiming.resetPitch()
        adaptiveTiming.resetPitch()
        swingDetection = null
        forest?.reset()
        detectedStrikeZone = null
        pitchForecast.reset()
        forestFailed = false
        consecutiveForestErrors = 0
        tracks.clear()
        locked = null
        previous?.release()
        previous = null
        lastRegion = null
        sceneChanging = false
        sceneUntil = 0
        candidateCount = 0
    }
    fun close() { reset(); forest?.close(); kernel.release() }
}


