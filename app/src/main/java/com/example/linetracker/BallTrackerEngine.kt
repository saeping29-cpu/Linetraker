package com.example.linetracker

import android.graphics.RectF
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.abs

data class BallDetectionResult(
    val x: Float, val y: Float, val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float, val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean, val isPredicted: Boolean = false,
    val isCurrentFrameCandidate: Boolean = false,
    val swingDelayMs: Long = 0L
)

data class CandidateEvidence(
    val x: Float,
    val y: Float,
    val radius: Float,
    val source: String,
    val outcome: String,
    val reason: String,
    val score: Double,
    val selected: Boolean = false,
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
    // Wider and higher to include the pitcher's release, while staying inside the field.
    // The available 320x406 capture shows the released ball above y=0.14.
    // Keep enough room above the mound for that first visible flight segment.
    var roiRatio = RectF(0.36f, 0.05f, 0.64f, 0.82f)
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)
    var swingTriggerYRatio = 0.60f
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    var candidateCount = 0
        private set
    var candidateReport = CandidateStageReport()
        private set

    private data class Sample(
        val x: Float,
        val y: Float,
        val r: Float,
        val quality: Double,
        val source: String,
        val motionSupport: Double = 0.0
    )
    private data class TrackingChoice(
        val sample: Sample?,
        val status: String,
        val continuityRejected: Int = 0,
        val distanceFromTrackPx: Double? = null,
        val continuityGatePx: Double? = null
    )
    private data class MovingLink(val previous: Sample, val current: Sample, val distance: Double)

    private var previous: Mat? = null
    private var lastRegion: Rect? = null
    private var sceneUntil = 0L
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960.0).coerceIn(0.5, 3.0)
    // Store only positions that were actually observed in a frame. These values are
    // used to associate candidates and never to draw or return a predicted position.
    private var lastObserved: Sample? = null
    private var lastObservedAtMs = 0L
    private var pendingRelock: Sample? = null
    private var pendingRelockAtMs = 0L
    private var pendingRelockFrames = 0
    private var pendingRelockTravelPx = 0f
    private var requireMovingReacquisition = false
    private var previousFrameCandidates: List<Sample> = emptyList()
    private var previousFrameCandidatesAtMs = 0L
    private var velocityX = 0f // measured screen pixels per millisecond
    private var velocityY = 0f
    private var accelerationY = 0f // measured screen pixels per millisecond squared
    private var hasVelocity = false
    private var stallFrames = 0
    private var strikePredictionFrames = 0
    private var swingTriggered = false

    fun processFrame(rgbaFrame: Mat, timestampMs: Long, allowSwing: Boolean = false): BallDetectionResult? {
        val left = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * roiRatio.width()).toInt().coerceIn(1, screenWidth - left)
        val height = (screenHeight * roiRatio.height()).toInt().coerceIn(1, screenHeight - top)
        val region = Rect(left, top, width, height)
        if (left + width > rgbaFrame.cols() || top + height > rgbaFrame.rows()) {
            candidateCount = 0
            candidateReport = CandidateStageReport(status = "INVALID_REGION")
            return null
        }
        val roi = Mat(rgbaFrame, region)
        val gray = Mat()
        val diff = Mat()
        val motion = Mat()
        val rgb = Mat()
        val hsv = Mat()
        val white = Mat()
        val topHat = Mat()
        val peakMask = Mat()
        val hierarchy = Mat()
        val whiteContours = ArrayList<MatOfPoint>()
        val peakContours = ArrayList<MatOfPoint>()
        var hasTemporalFrame = false
        candidateCount = 0
        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), 0.0)
            val old = previous
            if (old == null || lastRegion != region || old.rows() != gray.rows() || old.cols() != gray.cols()) {
                old?.release()
                previous = gray.clone()
                lastRegion = region
            } else {
                hasTemporalFrame = true
                Core.absdiff(gray, old, diff)
                gray.copyTo(old)
                Imgproc.threshold(diff, motion, 16.0, 255.0, Imgproc.THRESH_BINARY)
                val changed = Core.countNonZero(motion).toDouble() / (width.toDouble() * height)
                if (changed > 0.70 || Core.mean(diff).`val`[0] > 55.0) {
                    sceneUntil = timestampMs + 140
                }
            }
            sceneChanging = timestampMs < sceneUntil
            if (sceneChanging) {
                clearTracking(requireMotion = true)
                candidateReport = CandidateStageReport(status = "SCENE_CHANGE")
                return null
            }

            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 155.0), Scalar(180.0, 105.0, 255.0), white)
            Imgproc.morphologyEx(white, white, Imgproc.MORPH_OPEN, kernel)

            // Motion contributes supporting evidence, but never gates a bright candidate out.
            // This keeps a visible ball detectable when it overlaps a white uniform.
            val localKernelSize = (9.0 * scale).toInt().coerceIn(7, 25).let { if (it % 2 == 0) it + 1 else it }
            val localKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(localKernelSize.toDouble(), localKernelSize.toDouble()))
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

            var rejectedSmall = 0
            var rejectedBoundary = 0
            var rejectedLarge = 0
            var rejectedElongated = 0
            var rejectedShape = 0
            var rejectedContrast = 0
            val edgeMarginPx = maxOf(12, (8.0 * scale).toInt())
            val survivors = ArrayList<Sample>()
            val evidence = ArrayList<CandidateEvidence>()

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
                        var outcome = "REJECTED"
                        var reason = ""
                        var score = 0.0
                        var motionSupport = 0.0
                        val minArea = maxOf(2.0, 3.0 * scale * scale)
                        val maxArea = 260.0 * scale * scale
                        val aspect = maxOf(box.width, box.height).toDouble() / minOf(box.width, box.height).coerceAtLeast(1)
                        if (box.x < edgeMarginPx || box.y < edgeMarginPx ||
                            box.x + box.width > width - edgeMarginPx || box.y + box.height > height - edgeMarginPx) {
                            rejectedBoundary++
                            reason = "ROI_EDGE_MARGIN"
                        } else if (area < minArea) {
                            rejectedSmall++
                            reason = "AREA_TOO_SMALL"
                        } else if (area > maxArea) {
                            // Large bright regions often come from a uniform or a screen graphic.
                            // A local-peak proposal is still checked separately below for an overlapping ball.
                            rejectedLarge++
                            reason = "LARGE_BRIGHT_REGION_UNIFORM_OR_UI"
                        } else if (aspect > 2.2) {
                            rejectedElongated++
                            reason = "ELONGATED_UNIFORM_OR_UI"
                        } else {
                            val perimeter = Imgproc.arcLength(points, true)
                            val roundness = if (perimeter > 0.0) 4.0 * PI * area / (perimeter * perimeter) else 0.0
                            if (roundness < 0.28) {
                                rejectedShape++
                                reason = "SHAPE_NOT_COMPACT"
                            } else {
                                val pad = maxOf(2, (radius[0] * 1.5f).toInt())
                                val x0 = (box.x - pad).coerceAtLeast(0)
                                val y0 = (box.y - pad).coerceAtLeast(0)
                                val x1 = (box.x + box.width + pad).coerceAtMost(width)
                                val y1 = (box.y + box.height + pad).coerceAtMost(height)
                                val surround = Mat(gray, Rect(x0, y0, x1 - x0, y1 - y0))
                                val core = Mat(gray, box)
                                val contrast = try { Core.mean(core).`val`[0] - Core.mean(surround).`val`[0] }
                                    finally { core.release(); surround.release() }
                                if (contrast < 2.0) {
                                    rejectedContrast++
                                    reason = "LOW_LOCAL_CONTRAST"
                                } else {
                                    if (hasTemporalFrame) {
                                        val motionPatch = Mat(motion, Rect(x0, y0, x1 - x0, y1 - y0))
                                        motionSupport = try {
                                            Core.countNonZero(motionPatch).toDouble() / ((x1 - x0).toDouble() * (y1 - y0))
                                        } finally { motionPatch.release() }
                                    }
                                    // Motion raises a candidate's rank, but does not veto a ball
                                    // whose white center merges with a moving uniform.
                                    score = roundness + minOf(contrast / 80.0, 1.0) + minOf(motionSupport / 0.25, 1.0) * 0.45
                                    val sample = Sample(
                                        left + center.x.toFloat(), top + center.y.toFloat(), radius[0], score, source, motionSupport
                                    )
                                    val duplicate = survivors.firstOrNull {
                                        hypot((it.x - sample.x).toDouble(), (it.y - sample.y).toDouble()) <= maxOf(it.r, sample.r) * 0.8
                                    }
                                    if (duplicate == null) {
                                        survivors.add(sample)
                                        outcome = "SURVIVED"
                                        reason = ""
                                    } else {
                                        outcome = "DUPLICATE"
                                        reason = "SAME_LOCATION_AS_${duplicate.source.uppercase()}"
                                    }
                                }
                            }
                        }
                        evidence.add(CandidateEvidence(left + center.x.toFloat(), top + center.y.toFloat(), radius[0], source,
                            outcome, reason, score, motionSupport = motionSupport))
                    } finally { points.release() }
                }
            }

            inspect(whiteContours, "BRIGHT")
            inspect(peakContours, "LOCAL_PEAK")
            val ranked = survivors.sortedByDescending { it.quality }
            candidateCount = survivors.size
            val rawStatus = when {
                ranked.isNotEmpty() -> "CURRENT_FRAME_CANDIDATE"
                whiteContours.isEmpty() && peakContours.isEmpty() -> "NO_BRIGHT_COMPONENT"
                else -> "CANDIDATES_REJECTED"
            }
            val trackBefore = lastObserved
            val choice = chooseTrackedCandidate(ranked, timestampMs, width, height, rawStatus)
            previousFrameCandidates = ranked
            previousFrameCandidatesAtMs = timestampMs
            val chosen = choice.sample
            val selectedEvidence = evidence.map { item ->
                val isChosen = chosen != null && item.outcome == "SURVIVED" &&
                    hypot((item.x - chosen.x).toDouble(), (item.y - chosen.y).toDouble()) < 0.5
                val isJumpRejected = chosen == null && choice.continuityRejected > 0 && item.outcome == "SURVIVED" &&
                    (choice.status == "TRACK_STALL_REJECTED" || choice.status == "TRACK_DISCONTINUITY_REJECTED" ||
                        choice.status == "TRACK_REACQUIRING" || trackBefore == null)
                when {
                    isChosen -> item.copy(selected = true)
                    isJumpRejected -> item.copy(
                        outcome = "REJECTED",
                        reason = when {
                            choice.status == "TRACK_STALL_REJECTED" -> "STATIC_CANDIDATE_STALL"
                            trackBefore == null || choice.continuityGatePx == null -> "REACQUIRE_CONFIRMATION_PENDING"
                            else -> "TRACK_DISCONTINUITY_WAITING"
                        },
                        selected = false
                    )
                    else -> item
                }
            }
            candidateReport = CandidateStageReport(
                brightComponents = whiteContours.size,
                localPeakComponents = peakContours.size,
                rejectedSmall = rejectedSmall,
                rejectedBoundary = rejectedBoundary,
                rejectedLarge = rejectedLarge,
                rejectedElongated = rejectedElongated,
                rejectedShape = rejectedShape,
                rejectedContrast = rejectedContrast,
                continuityRejected = choice.continuityRejected,
                distanceFromTrackPx = choice.distanceFromTrackPx,
                continuityGatePx = choice.continuityGatePx,
                velocityX = if (hasVelocity) velocityX.toDouble() else null,
                velocityY = if (hasVelocity) velocityY.toDouble() else null,
                accelerationY = if (hasVelocity) accelerationY.toDouble() else null,
                stallFrames = stallFrames,
                survivorCount = survivors.size,
                status = choice.status,
                candidates = selectedEvidence.sortedWith(
                    compareByDescending<CandidateEvidence> { it.selected }
                        .thenByDescending { it.outcome == "SURVIVED" }
                        .thenByDescending { it.score }
                ).take(20)
            )
            return chosen?.let {
                toDetectionResult(it, timestampMs, allowSwing)
            }
        } finally {
            whiteContours.forEach { it.release() }
            peakContours.forEach { it.release() }
            roi.release(); gray.release(); diff.release(); motion.release(); rgb.release()
            hsv.release(); white.release(); topHat.release(); peakMask.release(); hierarchy.release()
        }
    }

    fun reset() {
        previous?.release()
        previous = null
        lastRegion = null
        sceneChanging = false
        sceneUntil = 0
        candidateCount = 0
        candidateReport = CandidateStageReport()
        previousFrameCandidates = emptyList()
        previousFrameCandidatesAtMs = 0L
        swingTriggered = false
        clearTracking(requireMotion = false)
    }

    /** Start a fresh pitch track; only subsequent observed frames may reacquire the ball. */
    fun beginPitch() {
        previous?.release()
        previous = null
        lastRegion = null
        sceneChanging = false
        sceneUntil = 0L
        clearTracking(requireMotion = true)
        strikePredictionFrames = 0
        swingTriggered = false
    }

    fun setExternalStatus(status: String) {
        candidateCount = 0
        candidateReport = CandidateStageReport(status = status)
    }

    fun close() { reset(); kernel.release() }

    private fun chooseTrackedCandidate(
        candidates: List<Sample>,
        timestampMs: Long,
        roiWidth: Int,
        roiHeight: Int,
        rawStatus: String
    ): TrackingChoice {
        if (candidates.isEmpty()) {
            if (lastObserved != null && timestampMs - lastObservedAtMs > 350L) {
                clearTracking(requireMotion = true)
            }
            clearPendingRelock()
            return TrackingChoice(null, rawStatus)
        }

        if (lastObserved != null && timestampMs - lastObservedAtMs > 350L) {
            clearTracking(requireMotion = true)
        }

        if (lastObserved == null) {
            if (!requireMovingReacquisition) {
                val first = candidates.first()
                rememberObserved(first, timestampMs)
                return TrackingChoice(first, rawStatus)
            }
            return advanceReacquisition(candidates, timestampMs, roiHeight)
        }

        val previous = lastObserved!!
        val dtMs = ((timestampMs - lastObservedAtMs).coerceAtLeast(1L)).toFloat()
        val expectedX = if (hasVelocity) velocityX * dtMs else 0f
        val expectedY = if (hasVelocity && velocityY > 0f) velocityY * dtMs + 0.5f * accelerationY * dtMs * dtMs else 0f
        val gateX = maxOf(8f * scale.toFloat(), roiWidth * 0.12f, kotlin.math.abs(expectedX) * 1.8f + roiWidth * 0.025f)
        val gateDown = maxOf(8f * scale.toFloat(), roiHeight * 0.28f, expectedY * 1.8f + roiHeight * 0.05f)
        val gateUp = maxOf(8f * scale.toFloat(), roiHeight * 0.04f)
        val gate = maxOf(gateX, gateDown)
        val nearby = candidates.mapNotNull { sample ->
            val residualX = sample.x - (previous.x + expectedX)
            val residualY = sample.y - (previous.y + expectedY)
            val distance = hypot((sample.x - previous.x).toDouble(), (sample.y - previous.y).toDouble())
            val downward = velocityY <= 0f || sample.y >= previous.y - gateUp
            if (kotlin.math.abs(residualX) <= gateX && residualY in -gateUp..gateDown && downward) sample to distance else null
        }

        if (nearby.isNotEmpty()) {
            val selected = nearby.maxByOrNull { (sample, distance) -> sample.quality - (distance / gate.coerceAtLeast(1f)) * 0.7 }?.first
                ?: nearby.first().first
            val distance = hypot((selected.x - previous.x).toDouble(), (selected.y - previous.y).toDouble())
            if (!observeStep(previous, selected, timestampMs)) {
                val rejected = candidates.size
                clearTracking(requireMotion = true, preserveFrameCandidates = true)
                return TrackingChoice(null, "TRACK_STALL_REJECTED", rejected, distance, gate.toDouble())
            }
            rememberObserved(selected, timestampMs)
            clearPendingRelock()
            return TrackingChoice(selected, "TRACK_CONTINUITY_ACCEPTED", 0, distance)
        }

        val farCount = candidates.count { sample ->
            val residualX = sample.x - (previous.x + expectedX)
            val residualY = sample.y - (previous.y + expectedY)
            kotlin.math.abs(residualX) > gateX || residualY < -gateUp || residualY > gateDown ||
                (velocityY > 0f && sample.y < previous.y - gateUp)
        }
        val relock = advanceReacquisition(candidates, timestampMs, roiHeight)
        if (relock.sample != null) return relock
        return TrackingChoice(
            null,
            if (relock.status == "TRACK_REACQUIRING") "TRACK_REACQUIRING" else "TRACK_DISCONTINUITY_REJECTED",
            farCount,
            candidates.firstOrNull()?.let { hypot((it.x - previous.x).toDouble(), (it.y - previous.y).toDouble()) },
            gate.toDouble()
        )
    }

    private fun advanceReacquisition(candidates: List<Sample>, timestampMs: Long, roiHeight: Int): TrackingChoice {
        val pending = pendingRelock
        val movingMatch = findMovingCandidate(candidates, timestampMs, roiHeight)
        val match = if (pending == null) null else {
            val elapsedSec = ((timestampMs - pendingRelockAtMs).coerceAtLeast(1L)) / 1000.0
            val gate = maxOf(5f * scale.toFloat(), minOf(roiHeight * 0.16f, roiHeight * 2.8f * elapsedSec.toFloat()))
            candidates.mapNotNull { sample ->
                val distance = hypot((sample.x - pending.x).toDouble(), (sample.y - pending.y).toDouble())
                if (distance <= gate) sample to distance else null
            }.maxByOrNull { (sample, distance) -> sample.quality - distance / gate.coerceAtLeast(1f) * 0.45 }
        }

        // If the pending point is a stationary UI element, switch the relock attempt
        // to a candidate that has moved across the last observed frames.
        if (movingMatch != null && (match == null || match.second < 1f) && movingMatch.distance >= 1.0) {
            pendingRelock = movingMatch.current
            pendingRelockAtMs = timestampMs
            pendingRelockFrames = 2
            pendingRelockTravelPx = movingMatch.distance.toFloat()
            if (movingMatch.distance >= 4.0 && movingMatch.current.motionSupport >= 0.08) {
                updateVelocity(movingMatch.previous, movingMatch.current,
                    (timestampMs - previousFrameCandidatesAtMs).coerceAtLeast(1L))
                rememberObserved(movingMatch.current, timestampMs)
                clearPendingRelock()
                requireMovingReacquisition = false
                return TrackingChoice(movingMatch.current, "TRACK_REACQUIRED", 0, movingMatch.distance)
            }
            return TrackingChoice(null, "TRACK_REACQUIRING", candidates.size)
        }

        if (pending == null || match == null) {
            pendingRelock = candidates.first()
            pendingRelockAtMs = timestampMs
            pendingRelockFrames = 1
            pendingRelockTravelPx = 0f
            return TrackingChoice(null, "TRACK_REACQUIRING", candidates.size)
        }

        val selected = match.first
        val step = match.second.toFloat()
        val priorPending = pendingRelock
        val priorPendingAtMs = pendingRelockAtMs
        pendingRelockTravelPx += step
        pendingRelockFrames++
        pendingRelock = selected
        pendingRelockAtMs = timestampMs

        // A remote candidate must form a short, moving sequence before it can replace
        // the current track. A fixed UI icon therefore cannot steal the location.
        val quickMovingLock = pendingRelockFrames >= 2 && pendingRelockTravelPx >= 4.0f && selected.motionSupport >= 0.08
        if (quickMovingLock || (pendingRelockFrames >= 3 && pendingRelockTravelPx >= 4.0f)) {
            if (priorPending != null) updateVelocity(priorPending, selected, (timestampMs - priorPendingAtMs).coerceAtLeast(1L))
            rememberObserved(selected, timestampMs)
            clearPendingRelock()
            requireMovingReacquisition = false
            return TrackingChoice(selected, "TRACK_REACQUIRED", 0, step.toDouble())
        }
        return TrackingChoice(null, "TRACK_REACQUIRING", candidates.size)
    }

    private fun findMovingCandidate(
        candidates: List<Sample>,
        timestampMs: Long,
        roiHeight: Int
    ): MovingLink? {
        if (previousFrameCandidates.isEmpty() || previousFrameCandidatesAtMs <= 0L) return null
        val elapsedSec = ((timestampMs - previousFrameCandidatesAtMs).coerceAtLeast(1L)) / 1000.0
        val gate = maxOf(5f * scale.toFloat(), minOf(roiHeight * 0.16f, roiHeight * 2.8f * elapsedSec.toFloat()))
        return candidates.mapNotNull { current ->
            var nearestPrevious: Sample? = null
            var nearestDistance = Double.POSITIVE_INFINITY
            for (previous in previousFrameCandidates) {
                val distance = hypot((current.x - previous.x).toDouble(), (current.y - previous.y).toDouble())
                if (distance < nearestDistance) {
                    nearestDistance = distance
                    nearestPrevious = previous
                }
            }
            val previous = nearestPrevious ?: return@mapNotNull null
            if (nearestDistance < 1.0 || nearestDistance > gate) null else MovingLink(previous, current, nearestDistance)
        }.maxByOrNull { link -> link.current.quality + minOf(link.distance / gate.coerceAtLeast(1f), 1.0) * 0.8 }
    }

    private fun rememberObserved(sample: Sample, timestampMs: Long) {
        lastObserved = sample
        lastObservedAtMs = timestampMs
    }

    private fun observeStep(previous: Sample, current: Sample, timestampMs: Long): Boolean {
        val elapsedMs = (timestampMs - lastObservedAtMs).coerceAtLeast(1L)
        val distance = hypot((current.x - previous.x).toDouble(), (current.y - previous.y).toDouble()).toFloat()
        val minimumMotionPx = 5f * (elapsedMs / 33f).coerceIn(0.5f, 2f)
        if (distance < minimumMotionPx) {
            stallFrames++
        } else {
            stallFrames = 0
            updateVelocity(previous, current, elapsedMs)
        }
        return stallFrames < 2
    }

    private fun updateVelocity(previous: Sample, current: Sample, elapsedMs: Long) {
        val dt = elapsedMs.coerceAtLeast(1L).toFloat()
        val measuredX = (current.x - previous.x) / dt
        val measuredY = (current.y - previous.y) / dt
        if (hasVelocity) {
            val priorVelocityY = velocityY
            velocityX = velocityX * 0.55f + measuredX * 0.45f
            velocityY = velocityY * 0.55f + measuredY * 0.45f
            val measuredAccelerationY = ((measuredY - priorVelocityY) / dt).coerceIn(-0.02f, 0.02f)
            accelerationY = accelerationY * 0.75f + measuredAccelerationY * 0.25f
        } else {
            velocityX = measuredX
            velocityY = measuredY
            accelerationY = 0f
            hasVelocity = true
        }
    }

    private fun toDetectionResult(sample: Sample, timestampMs: Long, allowSwing: Boolean): BallDetectionResult {
        var impactX = sample.x
        var impactY = sample.y
        var etaMs = Double.NaN
        var strikePredicted = false
        val targetY = screenHeight * swingTriggerYRatio
        val remainingY = targetY - sample.y
        if (hasVelocity && velocityY > 0.05f && remainingY >= 0f && remainingY <= screenHeight * 0.45f) {
            val timeToTarget = solveDownwardCrossingMs(remainingY)
            if (timeToTarget != null && timeToTarget in 0.0..450.0) {
                etaMs = timeToTarget
                impactX = sample.x + velocityX * timeToTarget.toFloat()
                impactY = targetY
                val zoneLeft = screenWidth * strikeZoneRatio.left - sample.r
                val zoneRight = screenWidth * strikeZoneRatio.right + sample.r
                val zoneTop = screenHeight * strikeZoneRatio.top
                val zoneBottom = screenHeight * strikeZoneRatio.bottom
                strikePredicted = targetY in zoneTop..zoneBottom && impactX in zoneLeft..zoneRight
            }
        }

        strikePredictionFrames = if (strikePredicted) (strikePredictionFrames + 1).coerceAtMost(5) else 0
        val triggerSwing = allowSwing && strikePredicted && strikePredictionFrames >= 2 && !swingTriggered
        if (triggerSwing) swingTriggered = true
        val delayMs = if (etaMs.isNaN()) 0L else (etaMs - latencyOffsetMs).coerceAtLeast(0.0).toLong()
        return BallDetectionResult(
            x = sample.x,
            y = sample.y,
            radius = sample.r,
            isStrikePredicted = strikePredicted,
            predictedImpactX = impactX,
            predictedImpactY = impactY,
            shouldTriggerSwing = triggerSwing,
            isPredicted = false,
            isCurrentFrameCandidate = true,
            swingDelayMs = delayMs
        )
    }

    private fun solveDownwardCrossingMs(distanceY: Float): Double? {
        val v = velocityY.toDouble()
        val a = accelerationY.toDouble()
        if (kotlin.math.abs(a) < 0.00001) {
            if (v <= 0.0) return null
            return distanceY.toDouble() / v
        }
        val discriminant = v * v + 2.0 * a * distanceY.toDouble()
        if (discriminant < 0.0) return null
        val root = kotlin.math.sqrt(discriminant)
        val first = (-v + root) / a
        val second = (-v - root) / a
        val firstValid = first > 0.0 && first.isFinite()
        val secondValid = second > 0.0 && second.isFinite()
        return when {
            firstValid && secondValid -> minOf(first, second)
            firstValid -> first
            secondValid -> second
            else -> null
        }
    }

    private fun clearPendingRelock() {
        pendingRelock = null
        pendingRelockAtMs = 0L
        pendingRelockFrames = 0
        pendingRelockTravelPx = 0f
    }

    private fun clearTracking(requireMotion: Boolean, preserveFrameCandidates: Boolean = false) {
        lastObserved = null
        lastObservedAtMs = 0L
        if (!preserveFrameCandidates) {
            previousFrameCandidates = emptyList()
            previousFrameCandidatesAtMs = 0L
        }
        clearPendingRelock()
        requireMovingReacquisition = requireMotion
        velocityX = 0f
        velocityY = 0f
        accelerationY = 0f
        hasVelocity = false
        stallFrames = 0
        strikePredictionFrames = 0
    }
}
