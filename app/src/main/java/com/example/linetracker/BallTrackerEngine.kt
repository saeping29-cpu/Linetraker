package com.example.linetracker

import android.graphics.RectF
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot

data class BallDetectionResult(
    val x: Float, val y: Float, val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float, val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean, val isPredicted: Boolean = false,
    val isCurrentFrameCandidate: Boolean = false,
    val swingDelayMs: Long = 0L,
    val isTrackConfirmed: Boolean = false,
    // Raw x/y remain the measured position; the HUD may use these filtered values.
    val displayX: Float = x,
    val displayY: Float = y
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
    val candidates: List<CandidateEvidence> = emptyList(),
    val rejectedNoMotion: Int = 0
)

/**
 * Small-object detector for low-resolution game capture.
 *
 * Candidate proposals are intentionally high-recall. A single observation is
 * shown as a yellow candidate; two spatially consistent moving observations
 * confirm a track. Only a confirmed observation may schedule a swing.
 */
class BallTrackerEngine(private val screenWidth: Int, private val screenHeight: Int) {
    // User-calibrated search box: left 42%, top 24%, right 58%, bottom 75%.
    var roiRatio = RectF(0.42f, 0.24f, 0.58f, 0.75f)
    // Keep the calibrated in-game strike-zone guide unchanged.
    var strikeZoneRatio = RectF(0.4505f, 0.4105f, 0.5508f, 0.6312f)
    var swingTriggerYRatio = 0.50f
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    var candidateCount = 0
        private set
    var candidateReport = CandidateStageReport()
        private set

    private data class Sample(
        val x: Float, val y: Float, val r: Float, val quality: Double,
        val source: String, val motionSupport: Double, val compactness: Double,
        val contrast: Double
    )
    private data class Choice(
        val sample: Sample?, val status: String,
        val rejected: Int = 0, val distance: Double? = null, val gate: Double? = null
    )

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
    private var missedFrames = 0
    private var stallFrames = 0
    private var swingTriggered = false
    private var displayFilterReady = false
    private var displayX = 0f
    private var displayY = 0f
    private var displayTimestampMs = 0L

    companion object {
        private const val MIN_PAIR_DT_MS = 12f
        private const val MAX_PAIR_DT_MS = 150f
        private const val MAX_TRACK_GAP_MS = 260f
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
        val brightMask = Mat()
        val topHat = Mat()
        val peakMask = Mat()
        val combinedMask = Mat()
        val motionMask = Mat()
        val movingBrightMask = Mat()
        try {
            // Do not blur or open the image before proposing candidates. At this
            // capture size those operations erase a 1–4 px baseball.
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            if (historyFrames >= 1) {
                Core.absdiff(gray, lumaPrev1, diff1)
                if (historyFrames >= 2) {
                    Core.absdiff(gray, lumaPrev2, diff2)
                    Core.max(diff1, diff2, motion)
                } else diff1.copyTo(motion)
                Imgproc.threshold(motion, motion, 12.0, 255.0, Imgproc.THRESH_BINARY)
            }
            if (!trackingEnabled || sceneChange || historyFrames == 0) {
                clearTrack()
                candidateReport = CandidateStageReport(
                    status = if (sceneChange) "SCENE_CHANGE" else externalStatus
                )
                return null
            }

            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            // Broad white/gray range: screen capture compression changes both hue
            // and brightness, so color is proposal evidence rather than identity.
            Core.inRange(hsv, Scalar(0.0, 0.0, 138.0), Scalar(180.0, 165.0, 255.0), brightMask)

            // Two complementary proposal maps catch bright balls and small local
            // highlights without depending on a single fixed object size.
            val localKernel = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE,
                Size( ninePixelKernel(width).toDouble(), ninePixelKernel(width).toDouble())
            )
            try {
                Imgproc.morphologyEx(gray, topHat, Imgproc.MORPH_TOPHAT, localKernel)
            } finally { localKernel.release() }
            Imgproc.threshold(topHat, peakMask, 10.0, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_or(brightMask, peakMask, combinedMask)
            Imgproc.threshold(motion, motionMask, 1.0, 255.0, Imgproc.THRESH_BINARY)
            Core.bitwise_and(combinedMask, motionMask, movingBrightMask)

            val grayBytes = ByteArray(width * height)
            gray.get(0, 0, grayBytes)
            val motionBytes = ByteArray(width * height)
            motionMask.get(0, 0, motionBytes)
            val samples = ArrayList<Sample>()
            val evidence = ArrayList<CandidateEvidence>()
            var brightComponents = 0
            var peakComponents = 0
            var small = 0
            var boundary = 0
            var large = 0
            var elongated = 0
            var shape = 0
            var contrastRejected = 0
            var noMotionRejected = 0

            fun motionSupportAt(cx: Float, cy: Float, radius: Float): Double {
                val r = maxOf(2f, radius * 1.8f)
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
                        if ((motionBytes[y * width + x].toInt() and 255) > 0) moving++
                    }
                }
                return if (total == 0) 0.0 else moving.toDouble() / total
            }

            fun inspect(mask: Mat, source: String) {
                val labels = Mat()
                val stats = Mat()
                val centroids = Mat()
                try {
                    val count = Imgproc.connectedComponentsWithStats(
                        mask, labels, stats, centroids, 8, CvType.CV_32S
                    )
                    if (source == "BRIGHT") brightComponents += (count - 1).coerceAtLeast(0)
                    else if (source == "LOCAL_PEAK") peakComponents += (count - 1).coerceAtLeast(0)
                    val labelIds = IntArray(width * height)
                    labels.get(0, 0, labelIds)
                    // connectedComponentsWithStats returns CV_32S statistics.
                    // Reading this Mat into a DoubleArray throws at runtime.
                    val statValues = IntArray(count * 5)
                    val centroidValues = DoubleArray(count * 2)
                    stats.get(0, 0, statValues)
                    centroids.get(0, 0, centroidValues)
                    for (label in 1 until count) {
                        val statOffset = label * 5
                        val x = statValues[statOffset + Imgproc.CC_STAT_LEFT].toInt()
                        val y = statValues[statOffset + Imgproc.CC_STAT_TOP].toInt()
                        val w = statValues[statOffset + Imgproc.CC_STAT_WIDTH].toInt()
                        val h = statValues[statOffset + Imgproc.CC_STAT_HEIGHT].toInt()
                        val area = statValues[statOffset + Imgproc.CC_STAT_AREA].toInt()
                        if (w <= 0 || h <= 0 || area <= 0) continue
                        val centroidOffset = label * 2
                        val cx = centroidValues[centroidOffset].toFloat()
                        val cy = centroidValues[centroidOffset + 1].toFloat()
                        val maxDim = maxOf(w, h)
                        val minDim = minOf(w, h).coerceAtLeast(1)
                        val aspect = maxDim.toFloat() / minDim
                        val radius = maxOf(1f, maxDim * 0.5f)
                        var reason = ""
                        var outcome = "SURVIVED"
                        var score = 0.0
                        var support = 0.0
                        var contrast = 0.0
                        // Fast pitches grow into a short motion streak. Keep the
                        // strict size ceiling for static maps, but let a moving
                        // component survive candidate generation so tracking can
                        // decide whether it continues the ball's path.
                        val maxCandidateDim = if (source == "MOTION_BRIGHT" || source == "LOCAL_PEAK") {
                            maxOf(24, (width * 0.14f).toInt())
                        } else {
                            maxOf(18, (width * 0.075f).toInt())
                        }
                        when {
                            cx < 1f || cy < 1f || cx >= width - 1f || cy >= height - 1f -> {
                                boundary++; outcome = "REJECTED"; reason = "ROI_EDGE"
                            }
                            area < 1 -> {
                                small++; outcome = "REJECTED"; reason = "AREA_TOO_SMALL"
                            }
                            maxDim > maxCandidateDim -> {
                                large++; outcome = "REJECTED"; reason = "OBJECT_TOO_LARGE"
                            }
                            aspect > 3.6f -> {
                                elongated++; outcome = "REJECTED"; reason = "ELONGATED_UI_OR_EDGE"
                            }
                            else -> {
                                val boxArea = (w * h).coerceAtLeast(1)
                                val fill = (area.toDouble() / boxArea).coerceIn(0.0, 1.0)
                                // A soft compactness score preserves blurred balls and
                                // partial occlusions; it no longer vetoes them outright.
                                val compactness = ((fill / 0.78).coerceAtMost(1.0) * 0.75 + 0.25)
                                    .coerceIn(0.25, 1.0)
                                val pad = maxOf(2, radius.toInt() * 2)
                                var coreSum = 0.0
                                var coreCount = 0
                                var ringSum = 0.0
                                var ringCount = 0
                                for (yy in (y - pad).coerceAtLeast(0)..(y + h + pad - 1).coerceAtMost(height - 1)) {
                                    for (xx in (x - pad).coerceAtLeast(0)..(x + w + pad - 1).coerceAtMost(width - 1)) {
                                        val idx = yy * width + xx
                                        val value = grayBytes[idx].toInt() and 255
                                        if (labelIds[idx] == label) {
                                            coreSum += value; coreCount++
                                        } else {
                                            ringSum += value; ringCount++
                                        }
                                    }
                                }
                                val coreMean = if (coreCount > 0) coreSum / coreCount else 0.0
                                val ringMean = if (ringCount > 0) ringSum / ringCount else coreMean
                                contrast = (coreMean - ringMean).coerceAtLeast(0.0)
                                support = motionSupportAt(cx, cy, radius)
                                val sizePenalty = if (maxDim > 10) (maxDim - 10) * 0.035 else 0.0
                                val elongationPenalty = ((aspect - 1.5f).coerceAtLeast(0f) * 0.10).toDouble()
                                score = compactness * 1.25 + (contrast / 50.0).coerceAtMost(1.35) +
                                    support * 1.35 - sizePenalty - elongationPenalty
                                val sample = Sample(
                                    left + cx, top + cy, radius, score, source,
                                    support, compactness, contrast
                                )
                                val duplicate = samples.any {
                                    hypot((it.x - sample.x).toDouble(), (it.y - sample.y).toDouble()) <=
                                        maxOf(3.0, (it.r + sample.r) * 0.7)
                                }
                                if (duplicate) {
                                    outcome = "DUPLICATE"; reason = "SAME_LOCATION"
                                } else if (source != "MOTION_BRIGHT" && support < 0.025) {
                                    // Keep static bright UI/background components in
                                    // diagnostics, but do not put them in the live pool.
                                    noMotionRejected++
                                    outcome = "REJECTED"; reason = "NO_TEMPORAL_MOTION"
                                } else {
                                    samples.add(sample)
                                    if (support < 0.06) reason = "MOTION_NOT_YET_CONFIRMED"
                                    else if (aspect > 2.1f) reason = "MOTION_BLUR_SOFT_PENALTY"
                                    else if (contrast < 2.0) reason = "LOW_CONTRAST_MOTION"
                                }
                            }
                        }
                        evidence.add(
                            CandidateEvidence(left + cx, top + cy, radius, source, outcome,
                                reason, score, motionSupport = support)
                        )
                    }
                } finally {
                    labels.release(); stats.release(); centroids.release()
                }
            }

            // The moving map comes first so a moving spot wins a duplicate tie.
            inspect(movingBrightMask, "MOTION_BRIGHT")
            inspect(brightMask, "BRIGHT")
            inspect(peakMask, "LOCAL_PEAK")
            val ranked = samples.sortedByDescending { it.quality }
            candidateCount = ranked.size
            val choice = choose(ranked, timestampMs, width, height)
            previousFrameCandidates = ranked
            previousFrameCandidatesAtMs = timestampMs
            val selected = choice.sample
            // Do not let an unrelated bright blob replace the marker during a
            // short miss while a confirmed track is still active.
            val provisional = if (selected == null && lastObserved == null) ranked
                .asSequence()
                .filter { isBallSized(it, width) && it.motionSupport >= 0.08 && inPitchCorridor(it) }
                .maxByOrNull { it.quality + it.motionSupport * 0.8 }
            else null
            val marked = selected ?: provisional
            val displayPoint = marked?.let { smoothForDisplay(it, timestampMs) }
            val reportEvidence = evidence.map {
                it.copy(selected = marked != null && it.outcome == "SURVIVED" &&
                    hypot((it.x - marked.x).toDouble(), (it.y - marked.y).toDouble()) < 2.0)
            }.sortedWith(compareByDescending<CandidateEvidence> { it.selected }
                .thenByDescending { it.outcome == "SURVIVED" }
                .thenByDescending { it.score }).take(24)
            val reportStatus = when {
                ranked.isEmpty() && evidence.isNotEmpty() -> "CANDIDATES_REJECTED"
                selected != null -> choice.status
                provisional != null -> "CURRENT_CANDIDATE_UNCONFIRMED"
                ranked.isEmpty() -> "NO_CANDIDATE_PROPOSAL"
                else -> choice.status
            }
            candidateReport = CandidateStageReport(
                brightComponents, peakComponents, small, boundary, large, elongated,
                shape, contrastRejected, choice.rejected, choice.distance, choice.gate,
                if (lastObserved != null) velocityX.toDouble() else null,
                if (lastObserved != null) velocityY.toDouble() else null,
                null, stallFrames, ranked.size, reportStatus, reportEvidence,
                rejectedNoMotion = noMotionRejected
            )
            return when {
                selected != null -> detection(selected, allowSwing, displayPoint!!)
                provisional != null -> candidateDisplay(provisional, displayPoint!!)
                else -> null
            }
        } finally {
            // Keep the last two frames even during standby so the first pitch
            // frame is not automatically lost when the camera gate opens.
            if (!gray.empty()) {
                val reusable = lumaPrev2
                lumaPrev2 = lumaPrev1
                lumaPrev1 = reusable
                gray.copyTo(lumaPrev1)
                historyFrames = (historyFrames + 1).coerceAtMost(2)
            }
            roi.release(); gray.release(); motion.release(); diff1.release(); diff2.release()
            rgb.release(); hsv.release(); brightMask.release(); topHat.release(); peakMask.release()
            combinedMask.release(); motionMask.release(); movingBrightMask.release()
        }
    }

    private fun ninePixelKernel(width: Int): Int =
        ((width / 38).coerceIn(7, 13)).let { if (it % 2 == 0) it + 1 else it }

    private fun choose(candidates: List<Sample>, now: Long, width: Int, height: Int): Choice {
        val active = lastObserved
        if (active != null) {
            val dt = (now - lastObservedAtMs).toFloat()
            if (dt <= 0f || dt > MAX_TRACK_GAP_MS) {
                clearTrack()
                return Choice(null, "TRACK_EXPIRED", candidates.size)
            }
            val px = active.x + velocityX * dt
            val py = active.y + velocityY * dt
            val speed = hypot(velocityX.toDouble(), velocityY.toDouble()).toFloat()
            val gate = maxOf(34f, (speed * dt * 1.8f + 28f).coerceAtMost(width * 0.62f))
            val match = candidates.asSequence()
                .filter { isBallSized(it, width) && it.motionSupport >= 0.025 }
                .map { candidate ->
                    val distance = hypot((candidate.x - px).toDouble(), (candidate.y - py).toDouble())
                    candidate to distance
                }
                .filter { it.second <= gate }
                .minByOrNull { (candidate, distance) ->
                    distance - candidate.quality * 6.0 - candidate.motionSupport * 16.0
                }
            if (match == null) {
                missedFrames++
                if (missedFrames >= 3) clearTrack()
                return Choice(null, "TRACK_OBSERVATION_MISSING", candidates.size, gate = gate.toDouble())
            }
            val (sample, distance) = match
            val step = hypot((sample.x - active.x).toDouble(), (sample.y - active.y).toDouble())
            stallFrames = if (step < 1.5) stallFrames + 1 else 0
            if (stallFrames >= 3) {
                clearTrack()
                return Choice(null, "STATIC_LOCK_RELEASED", candidates.size, step, gate.toDouble())
            }
            val measuredX = (sample.x - active.x) / dt
            val measuredY = (sample.y - active.y) / dt
            velocityX = velocityX * 0.35f + measuredX * 0.65f
            velocityY = velocityY * 0.35f + measuredY * 0.65f
            lastObserved = sample
            lastObservedAtMs = now
            missedFrames = 0
            return Choice(sample, "TRACK_OBSERVATION_CONFIRMED", candidates.size, distance, gate.toDouble())
        }

        stallFrames = 0
        val dt = (now - previousFrameCandidatesAtMs).toFloat()
        if (previousFrameCandidatesAtMs > 0 && dt in MIN_PAIR_DT_MS..MAX_PAIR_DT_MS) {
            var best: Pair<Sample, Sample>? = null
            var bestScore = Double.NEGATIVE_INFINITY
            val maxStep = maxOf(width * 0.62f, 72f)
            for (previous in previousFrameCandidates) {
                if (!isBallSized(previous, width)) continue
                for (current in candidates) {
                    if (!isBallSized(current, width)) continue
                    val dx = current.x - previous.x
                    val dy = current.y - previous.y
                    val step = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (step < 2.8f || step > maxStep) continue
                    if (maxOf(previous.motionSupport, current.motionSupport) < 0.06) continue
                    val xNorm = (current.x - screenWidth * roiRatio.left) / (screenWidth * (roiRatio.right - roiRatio.left))
                    val yNorm = (current.y - screenHeight * roiRatio.top) / (screenHeight * (roiRatio.bottom - roiRatio.top))
                    // The calibration rectangle is the full allowed search area;
                    // do not silently shrink it with a second hidden corridor.
                    if (xNorm !in 0.0f..1.0f || yNorm !in 0.0f..1.0f) continue
                    val speedPenalty = (step / dt - 8f).coerceAtLeast(0f) * 0.025
                    val score = previous.quality + current.quality +
                        (previous.motionSupport + current.motionSupport) * 1.0 +
                        (previous.compactness + current.compactness) * 0.3 - speedPenalty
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
                lastObserved = current
                lastObservedAtMs = now
                missedFrames = 0
                return Choice(current, "TRACK_ACQUIRED_FROM_MOTION_PAIR")
            }
        }
        return Choice(null, if (candidates.isEmpty()) "NO_CANDIDATE_PROPOSAL" else "CANDIDATE_NOT_YET_TRACKED", candidates.size)
    }

    private fun isBallSized(sample: Sample, roiWidth: Int): Boolean {
        val singleFrameMaxRadius = maxOf(10f, roiWidth * 0.055f)
        val motionBlurMaxRadius = maxOf(12f, roiWidth * 0.08f)
        val maxRadius = if (sample.motionSupport >= 0.08) {
            maxOf(singleFrameMaxRadius, motionBlurMaxRadius)
        } else {
            singleFrameMaxRadius
        }
        return sample.r <= maxRadius && sample.compactness >= 0.25
    }

    private fun inPitchCorridor(sample: Sample): Boolean {
        val roiWidth = screenWidth * (roiRatio.right - roiRatio.left)
        val roiHeight = screenHeight * (roiRatio.bottom - roiRatio.top)
        val xNorm = (sample.x - screenWidth * roiRatio.left) / roiWidth
        val yNorm = (sample.y - screenHeight * roiRatio.top) / roiHeight
        return xNorm in 0.0f..1.0f && yNorm in 0.0f..1.0f
    }

    private fun smoothForDisplay(sample: Sample, timestampMs: Long): Pair<Float, Float> {
        if (!displayFilterReady) {
            displayX = sample.x
            displayY = sample.y
            displayTimestampMs = timestampMs
            displayFilterReady = true
            return displayX to displayY
        }

        val dt = (timestampMs - displayTimestampMs).toFloat()
        if (dt <= 0f || dt > 120f) {
            displayX = sample.x
            displayY = sample.y
            displayTimestampMs = timestampMs
            return displayX to displayY
        }

        // Measurement-only adaptive EMA: no extrapolated point is shown when
        // the detector has no current-frame observation.
        val errorX = sample.x - displayX
        val errorY = sample.y - displayY
        val errorLength = hypot(errorX.toDouble(), errorY.toDouble()).toFloat()
        val alpha = if (errorLength > maxOf(8f, sample.r * 2f)) 0.92f else 0.72f
        displayX += alpha * errorX
        displayY += alpha * errorY
        displayTimestampMs = timestampMs
        return displayX to displayY
    }

    private fun candidateDisplay(sample: Sample, displayPoint: Pair<Float, Float>): BallDetectionResult =
        BallDetectionResult(
            sample.x, sample.y, sample.r,
            false, sample.x, sample.y,
            false, isPredicted = false, isCurrentFrameCandidate = true,
            swingDelayMs = 0L, isTrackConfirmed = false,
            displayX = displayPoint.first, displayY = displayPoint.second
        )

    private fun detection(
        sample: Sample, allowSwing: Boolean, displayPoint: Pair<Float, Float>
    ): BallDetectionResult {
        val targetY = screenHeight * (strikeZoneRatio.top + strikeZoneRatio.height() * swingTriggerYRatio)
        val zoneLeft = screenWidth * strikeZoneRatio.left
        val zoneRight = screenWidth * strikeZoneRatio.right
        val zoneTop = screenHeight * strikeZoneRatio.top
        val zoneBottom = screenHeight * strikeZoneRatio.bottom
        // A fixed bright HUD marker inside the strike zone must never count as a
        // pitch. Confirmed motion is required even when the point is in the box.
        val movingPitch = hypot(velocityX.toDouble(), velocityY.toDouble()) >= 0.065
        val alreadyInZone = movingPitch && sample.x in zoneLeft..zoneRight && sample.y in zoneTop..zoneBottom
        val eta = when {
            !movingPitch -> null
            alreadyInZone -> 0.0
            abs(velocityY) < 0.025f -> null
            else -> ((targetY - sample.y) / velocityY).toDouble()
                .takeIf { it in 0.0..420.0 }
        }
        val impactX = if (eta != null) sample.x + velocityX * eta.toFloat() else sample.x
        val strike = alreadyInZone || (eta != null && impactX in zoneLeft..zoneRight)
        // x/y stay the measured current-frame location. displayX/displayY only
        // calm HUD jitter; the existing crossing estimate remains separate.
        val tapWindowMs = latencyOffsetMs + 40L
        val trigger = allowSwing && strike && eta != null && eta <= tapWindowMs && !swingTriggered
        if (trigger) swingTriggered = true
        val delay = if (eta == null) 0L else (eta - latencyOffsetMs).coerceIn(0.0, 65.0).toLong()
        return BallDetectionResult(
            sample.x, sample.y, sample.r, strike,
            impactX, if (eta != null) targetY else sample.y,
            trigger, isPredicted = false, isCurrentFrameCandidate = true,
            swingDelayMs = delay, isTrackConfirmed = true,
            displayX = displayPoint.first, displayY = displayPoint.second
        )
    }

    private fun clearTrack() {
        lastObserved = null
        lastObservedAtMs = 0L
        previousFrameCandidates = emptyList()
        previousFrameCandidatesAtMs = 0L
        velocityX = 0f
        velocityY = 0f
        missedFrames = 0
        stallFrames = 0
        displayFilterReady = false
        displayX = 0f
        displayY = 0f
        displayTimestampMs = 0L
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

    /** Keep image history across the UI-to-pitch transition. */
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
        clearTrack()
        clearHistory()
    }
}
