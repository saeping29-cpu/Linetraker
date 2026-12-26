package com.example.linetracker

import android.graphics.RectF
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

data class BallDetectionResult(
    val x: Float, val y: Float, val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float, val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean, val isPredicted: Boolean = false,
    val isCurrentFrameCandidate: Boolean = false,
    val swingDelayMs: Long = 0L
)

data class CandidateEvidence(
    val x: Float, val y: Float, val radius: Float,
    val source: String, val outcome: String, val reason: String,
    val score: Double, val selected: Boolean = false,
    val motionSupport: Double = 0.0
)

data class CandidateStageReport(
    val brightComponents: Int = 0,
    val localPeakComponents: Int = 0,
    val rejectedSmall: Int = 0,
    val rejectedBoundary: Int = 0,
    val rejectedLarge: Int = 0,
    val rejectedElongated: Int = 0,
    val rejectedShape: Int = 0,
    val rejectedContrast: Int = 0,
    val continuityRejected: Int = 0,
    val distanceFromTrackPx: Double? = null,
    val continuityGatePx: Double? = null,
    val velocityX: Double? = null,
    val velocityY: Double? = null,
    val accelerationY: Double? = null,
    val stallFrames: Int = 0,
    val survivorCount: Int = 0,
    val status: String = "NO_BRIGHT_COMPONENT",
    val candidates: List<CandidateEvidence> = emptyList()
)

class BallTrackerEngine(private val screenWidth: Int, private val screenHeight: Int) {
    var roiRatio = RectF(0.36f, 0.19f, 0.64f, 0.92f)
    // Strike-zone edges are normalized against the full screen, matching the in-game box.
    var strikeZoneRatio = RectF(0.4505f, 0.4105f, 0.5508f, 0.6312f)
    // Impact line is normalized within the visible strike zone.
    var swingTriggerYRatio = 0.50f
    // Estimated input latency used to schedule the tap after entering the impact gate.
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    var candidateCount = 0
        private set
    var candidateReport = CandidateStageReport()
        private set

    private data class Sample(
        val x: Float, val y: Float, val r: Float, val quality: Double,
        val source: String, val motionSupport: Double, val compactness: Double
    )
    private data class Choice(val sample: Sample?, val status: String, val rejected: Int = 0, val distance: Double? = null)

    private var lumaPrev1 = Mat()
    private var lumaPrev2 = Mat()
    private var historyFrames = 0
    private var lastRegion: Rect? = null
    private var lastObserved: Sample? = null
    private var lastObservedAtMs = 0L
    private var previousFrameCandidates: List<Sample> = emptyList()
    private var previousFrameCandidatesAtMs = 0L
    private var velocityX = 0f
    private var velocityY = 0f
    private var accelerationY = INITIAL_AY
    private var stallFrames = 0
    private var swingTriggered = false
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960.0).coerceIn(0.5, 3.0)

    companion object {
        private const val INITIAL_AY = 0.0018f
    }

    fun processFrame(
        rgbaFrame: Mat, timestampMs: Long, allowSwing: Boolean = false,
        trackingEnabled: Boolean = true, externalStatus: String = "STANDBY",
        sceneChange: Boolean = false
    ): BallDetectionResult? {
        candidateCount = 0
        sceneChanging = sceneChange
        val left = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * roiRatio.right).toInt().coerceIn(left + 1, screenWidth) - left
        val height = (screenHeight * roiRatio.bottom).toInt().coerceIn(top + 1, screenHeight) - top
        val region = Rect(left, top, width, height)
        if (left + width > rgbaFrame.cols() || top + height > rgbaFrame.rows()) {
            clearTrack()
            clearHistory()
            candidateReport = CandidateStageReport(status = "INVALID_REGION")
            return null
        }
        if (lastRegion != region) {
            clearHistory()
            clearTrack()
            lastRegion = region
        }

        val roi = Mat(rgbaFrame, region)
        val gray = Mat()
        val motion = Mat()
        val diff1 = Mat()
        val diff2 = Mat()
        val rgb = Mat()
        val hsv = Mat()
        val white = Mat()
        val topHat = Mat()
        val peakMask = Mat()
        val hierarchy = Mat()
        val whiteContours = ArrayList<MatOfPoint>()
        val peakContours = ArrayList<MatOfPoint>()
        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), 0.0)
            if (historyFrames >= 1) {
                Core.absdiff(gray, lumaPrev1, diff1)
                if (historyFrames >= 2) {
                    Core.absdiff(gray, lumaPrev2, diff2)
                    Core.max(diff1, diff2, motion)
                } else diff1.copyTo(motion)
                Imgproc.threshold(motion, motion, 16.0, 255.0, Imgproc.THRESH_BINARY)
            }
            if (!trackingEnabled || sceneChange || historyFrames == 0) {
                clearTrack()
                candidateReport = CandidateStageReport(status = if (sceneChange) "SCENE_CHANGE" else externalStatus)
                return null
            }

            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 155.0), Scalar(180.0, 105.0, 255.0), white)
            Imgproc.morphologyEx(white, white, Imgproc.MORPH_OPEN, kernel)
            val kernelSize = (9.0 * scale).toInt().coerceIn(7, 25).let { if (it % 2 == 0) it + 1 else it }
            val localKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kernelSize.toDouble(), kernelSize.toDouble()))
            try {
                Imgproc.morphologyEx(gray, topHat, Imgproc.MORPH_TOPHAT, localKernel)
            } finally { localKernel.release() }
            Imgproc.threshold(topHat, peakMask, 14.0, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_and(peakMask, white, peakMask)
            val whiteInput = white.clone()
            val peakInput = peakMask.clone()
            try {
                Imgproc.findContours(whiteInput, whiteContours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
                Imgproc.findContours(peakInput, peakContours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            } finally { whiteInput.release(); peakInput.release() }

            val maskBytes = ByteArray(width * height)
            motion.get(0, 0, maskBytes)
            val grayBytes = ByteArray(width * height)
            gray.get(0, 0, grayBytes)
            val survivors = ArrayList<Sample>()
            val evidence = ArrayList<CandidateEvidence>()
            var small = 0
            var boundary = 0
            var large = 0
            var elongated = 0
            var shape = 0
            var contrastRejected = 0

            fun supportAt(cx: Float, cy: Float, radius: Float): Double {
                val r = maxOf(2f, radius * 1.5f)
                val x0 = (cx - r).toInt().coerceAtLeast(0)
                val x1 = (cx + r).toInt().coerceAtMost(width - 1)
                val y0 = (cy - r).toInt().coerceAtLeast(0)
                val y1 = (cy + r).toInt().coerceAtMost(height - 1)
                var total = 0
                var moving = 0
                for (y in y0..y1) for (x in x0..x1) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy <= r * r) {
                        total++
                        if (maskBytes[y * width + x].toInt() != 0) moving++
                    }
                }
                return if (total == 0) 0.0 else moving.toDouble() / total
            }

            fun inspect(contours: List<MatOfPoint>, source: String) {
                for (contour in contours) {
                    val area = Imgproc.contourArea(contour)
                    val box = Imgproc.boundingRect(contour)
                    if (box.width <= 0 || box.height <= 0) continue
                    val points = MatOfPoint2f(*contour.toArray())
                    try {
                        val center = Point()
                        val radius = FloatArray(1)
                        Imgproc.minEnclosingCircle(points, center, radius)
                        val cx = center.x.toFloat()
                        val cy = center.y.toFloat()
                        val marginX = width * 0.025f
                        val marginY = height * 0.025f
                        val aspect = maxOf(box.width, box.height).toDouble() / minOf(box.width, box.height)
                        var reason = ""
                        var score = 0.0
                        var support = 0.0
                        var outcome = "REJECTED"
                        if (cx - radius[0] < marginX || cy - radius[0] < marginY ||
                            cx + radius[0] > width - marginX || cy + radius[0] > height - marginY) {
                            boundary++; reason = "ROI_EDGE_MARGIN"
                        } else if (area < maxOf(2.0, 3.0 * scale * scale)) {
                            small++; reason = "AREA_TOO_SMALL"
                        } else if (area > 260.0 * scale * scale) {
                            large++; reason = "LARGE_BRIGHT_REGION"
                        } else if (aspect > 2.2) {
                            elongated++; reason = "ELONGATED"
                        } else {
                            val perimeter = Imgproc.arcLength(points, true)
                            val roundness = if (perimeter > 0.0) 4.0 * PI * area / (perimeter * perimeter) else 0.0
                            if (roundness < 0.28) {
                                shape++; reason = "SHAPE_NOT_COMPACT"
                            } else {
                                support = supportAt(cx, cy, radius[0])
                                val pad = maxOf(2, (radius[0] * 1.5f).toInt())
                                var sum = 0.0
                                var n = 0
                                for (y in (box.y - pad).coerceAtLeast(0) until (box.y + box.height + pad).coerceAtMost(height)) {
                                    for (x in (box.x - pad).coerceAtLeast(0) until (box.x + box.width + pad).coerceAtMost(width)) {
                                        if (x < box.x || x >= box.x + box.width || y < box.y || y >= box.y + box.height) {
                                            sum += (grayBytes[y * width + x].toInt() and 255)
                                            n++
                                        }
                                    }
                                }
                                val core = Mat(gray, box)
                                val coreMean = try { Core.mean(core).`val`[0] } finally { core.release() }
                                val contrast = coreMean - if (n > 0) sum / n else coreMean
                                // Motion support is evidence, not a hard gate: a tiny or
                                // white-on-white ball can occupy too few changed pixels.
                                // Static low-contrast specks still fail; moving low-contrast
                                // candidates remain available for the two-frame trajectory gate.
                                if (contrast < 2.0 && support < 0.08) {
                                    contrastRejected++; reason = "LOW_LOCAL_CONTRAST"
                                } else {
                                    val rNorm = radius[0] / screenWidth
                                    val penalty = if (rNorm > 0.032f) (rNorm - 0.032f) * 20.0 else 0.0
                                    val lowMotionPenalty = if (support < 0.22) 0.12 else 0.0
                                    score = roundness + minOf(contrast / 80.0, 1.0) + support * 0.45 - penalty - lowMotionPenalty
                                    val sample = Sample(left + cx, top + cy, radius[0], score, source, support, roundness)
                                    val duplicate = survivors.any {
                                        hypot((it.x - sample.x).toDouble(), (it.y - sample.y).toDouble()) <= maxOf(it.r, sample.r) * 0.8
                                    }
                                    if (duplicate) {
                                        outcome = "DUPLICATE"; reason = "SAME_LOCATION"
                                    } else {
                                        survivors.add(sample)
                                        outcome = "SURVIVED"
                                        if (support < 0.22) reason = "LOW_MOTION_SOFT_PENALTY"
                                        else if (contrast < 2.0) reason = "LOW_CONTRAST_MOTION_CONFIRMED"
                                    }
                                }
                            }
                        }
                        evidence.add(CandidateEvidence(left + cx, top + cy, radius[0], source, outcome, reason, score, motionSupport = support))
                    } finally { points.release() }
                }
            }
            inspect(whiteContours, "BRIGHT")
            inspect(peakContours, "LOCAL_PEAK")
            val ranked = survivors.sortedByDescending { it.quality }
            candidateCount = ranked.size
            val choice = choose(ranked, timestampMs, left, top, width, height)
            previousFrameCandidates = ranked
            previousFrameCandidatesAtMs = timestampMs
            val selected = choice.sample
            val reportEvidence = evidence.map {
                it.copy(selected = selected != null && it.outcome == "SURVIVED" &&
                    hypot((it.x - selected.x).toDouble(), (it.y - selected.y).toDouble()) < 0.5)
            }.sortedWith(compareByDescending<CandidateEvidence> { it.selected }
                .thenByDescending { it.outcome == "SURVIVED" }.thenByDescending { it.score }).take(20)
            val reportStatus = if (ranked.isEmpty() && (whiteContours.isNotEmpty() || peakContours.isNotEmpty())) {
                "CANDIDATES_REJECTED"
            } else choice.status
            candidateReport = CandidateStageReport(
                whiteContours.size, peakContours.size, small, boundary, large, elongated,
                shape, contrastRejected, choice.rejected, choice.distance, 45.0,
                if (lastObserved != null) velocityX.toDouble() else null,
                if (lastObserved != null) velocityY.toDouble() else null,
                if (lastObserved != null) accelerationY.toDouble() else null,
                stallFrames, ranked.size, reportStatus, reportEvidence
            )
            return selected?.let { detection(it, left, top, width, height, allowSwing) }
        } finally {
            // Advance the two-frame luma history even while the camera is idle.
            if (!gray.empty()) {
                val reusable = lumaPrev2
                lumaPrev2 = lumaPrev1
                lumaPrev1 = reusable
                gray.copyTo(lumaPrev1)
                historyFrames = (historyFrames + 1).coerceAtMost(2)
            }
            whiteContours.forEach { it.release() }
            peakContours.forEach { it.release() }
            roi.release(); gray.release(); motion.release(); diff1.release(); diff2.release()
            rgb.release(); hsv.release(); white.release(); topHat.release(); peakMask.release(); hierarchy.release()
        }
    }

    private fun choose(
        candidates: List<Sample>, now: Long, left: Int, top: Int, width: Int, height: Int
    ): Choice {
        val active = lastObserved
        if (active != null) {
            val dt = (now - lastObservedAtMs).toFloat()
            if (dt <= 0f || dt > 350f) {
                clearTrack()
                return Choice(null, "TRACK_EXPIRED", candidates.size)
            }
            val px = active.x + velocityX * dt
            val py = active.y + velocityY * dt + 0.5f * accelerationY * dt * dt
            val match = candidates.filter {
                val dx = it.x - px
                val dy = it.y - py
                isBallLike(it, width) && abs(dx) <= 45f && dy in -28f..135f && it.y - active.y >= -2f
            }.minByOrNull {
                hypot((it.x - px).toDouble(), (it.y - py).toDouble()) - it.quality * 3.0
            }
            if (match == null) {
                // Do not hold a stale jersey/background lock for the full 350 ms.
                // Re-seed from the next pair of current-frame candidates instead.
                clearTrack()
                return Choice(null, "TRACK_DISCONTINUITY_REJECTED", candidates.size)
            }
            val distance = hypot((match.x - active.x).toDouble(), (match.y - active.y).toDouble())
            stallFrames = if (distance < 4.0) stallFrames + 1 else 0
            if (stallFrames >= 2) {
                clearTrack()
                stallFrames = 2
                return Choice(null, "TRACK_STALL_REJECTED", candidates.size, distance)
            }
            val measuredX = (match.x - active.x) / dt
            val measuredY = (match.y - active.y) / dt
            val measuredAy = ((measuredY - velocityY) / dt).coerceIn(0f, 0.02f)
            velocityX = velocityX * 0.55f + measuredX * 0.45f
            velocityY = velocityY * 0.55f + measuredY * 0.45f
            accelerationY = accelerationY * 0.75f + measuredAy * 0.25f
            lastObserved = match
            lastObservedAtMs = now
            return Choice(match, "TRACK_CONTINUITY_ACCEPTED", distance = distance)
        }
        stallFrames = 0
        val dt = (now - previousFrameCandidatesAtMs).toFloat()
        if (previousFrameCandidatesAtMs > 0 && dt > 0f && dt <= 100f) {
            var best: Pair<Sample, Sample>? = null
            var bestScore = Double.NEGATIVE_INFINITY
            for (previous in previousFrameCandidates) {
                val xNorm = (previous.x - left) / width
                val yNorm = (previous.y - top) / height
                // The candidate may first become visible in the strike zone or
                // below it after the batting camera changes. Keep the seed in the
                // central flight corridor without requiring a high release point.
                if (!isBallLike(previous, width) || xNorm !in 0.20f..0.80f || yNorm !in 0.08f..0.84f) continue
                for (current in candidates) {
                    val currentXNorm = (current.x - left) / width
                    val currentYNorm = (current.y - top) / height
                    if (!isBallLike(current, width) || currentXNorm !in 0.20f..0.80f || currentYNorm !in 0.08f..0.88f) continue
                    val vx = (current.x - previous.x) / dt
                    val vy = (current.y - previous.y) / dt
                    if (vy !in 0.16f..5.50f || abs(vx) > vy * 1.15f + 0.12f) continue
                    val score = previous.quality + current.quality +
                        (previous.motionSupport + current.motionSupport) * 0.35 +
                        (previous.compactness + current.compactness) * 0.25
                    if (score > bestScore) {
                        bestScore = score
                        best = previous to current
                    }
                }
            }
            if (best != null) {
                val (previous, current) = best
                velocityX = (current.x - previous.x) / dt
                velocityY = (current.y - previous.y) / dt
                accelerationY = INITIAL_AY
                lastObserved = current
                lastObservedAtMs = now
                return Choice(current, "TRACK_ACQUIRED")
            }
        }
        return Choice(null, if (candidates.isEmpty()) "NO_BRIGHT_COMPONENT" else "RELEASE_SEED_REJECTED", candidates.size)
    }

    private fun isBallLike(sample: Sample, roiWidth: Int): Boolean {
        // At the recorded ROI scale the ball is a small compact spot. This rejects
        // most jersey patches and UI blobs while retaining a little blur margin.
        val maxRadius = (roiWidth * 0.045f).coerceAtLeast(7f)
        return sample.r <= maxRadius && sample.compactness >= 0.30 && sample.motionSupport >= 0.12
    }

    private fun detection(
        sample: Sample, left: Int, top: Int, width: Int, height: Int, allowSwing: Boolean
    ): BallDetectionResult {
        val targetY = screenHeight * (strikeZoneRatio.top + strikeZoneRatio.height() * swingTriggerYRatio)
        val remainY = targetY - sample.y
        val eta = if (velocityY > 0f && remainY >= 0f) solveDownwardCrossingMs(remainY) else null
        val impactX = if (eta != null) sample.x + velocityX * eta.toFloat() else sample.x
        val xNorm = impactX / screenWidth
        val yNorm = targetY / screenHeight
        val strike = eta != null && xNorm in strikeZoneRatio.left..strikeZoneRatio.right &&
            yNorm in strikeZoneRatio.top..strikeZoneRatio.bottom
        val trigger = allowSwing && strike && eta != null && eta <= 65.0 && !swingTriggered
        if (trigger) swingTriggered = true
        return BallDetectionResult(
            sample.x, sample.y, sample.r, strike, impactX, targetY,
            trigger, false, true, if (eta != null) (eta - latencyOffsetMs).coerceAtLeast(0.0).toLong() else 0L
        )
    }

    private fun solveDownwardCrossingMs(remainY: Float): Double? {
        val v = velocityY.toDouble()
        val a = accelerationY.toDouble()
        val d = remainY.toDouble()
        if (abs(a) < 1e-8) return if (v > 0.0) d / v else null
        val discriminant = v * v + 2.0 * a * d
        if (discriminant < 0.0) return null
        val denominator = v + sqrt(discriminant)
        return if (denominator > 0.0) (2.0 * d / denominator).takeIf { it.isFinite() && it >= 0.0 } else null
    }

    private fun clearTrack() {
        lastObserved = null
        lastObservedAtMs = 0L
        previousFrameCandidates = emptyList()
        previousFrameCandidatesAtMs = 0L
        velocityX = 0f
        velocityY = 0f
        accelerationY = INITIAL_AY
        stallFrames = 0
    }

    private fun clearHistory() {
        lumaPrev1.release()
        lumaPrev2.release()
        lumaPrev1 = Mat()
        lumaPrev2 = Mat()
        historyFrames = 0
        lastRegion = null
    }

    fun reset() {
        clearTrack()
        clearHistory()
        swingTriggered = false
        sceneChanging = false
        candidateCount = 0
        candidateReport = CandidateStageReport()
    }

    /** Keep luma history across the UI-to-pitch transition. */
    fun beginPitch() {
        clearTrack()
        swingTriggered = false
        sceneChanging = false
    }

    fun setExternalStatus(status: String) {
        candidateCount = 0
        candidateReport = CandidateStageReport(status = status)
    }

    fun close() {
        reset()
        lumaPrev1.release()
        lumaPrev2.release()
        kernel.release()
    }
}
