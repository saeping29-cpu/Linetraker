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
    val isCurrentFrameCandidate: Boolean = false
)

data class CandidateEvidence(
    val x: Float,
    val y: Float,
    val radius: Float,
    val source: String,
    val outcome: String,
    val reason: String,
    val score: Double,
    val selected: Boolean = false
)

data class CandidateStageReport(
    val brightComponents: Int = 0,
    val localPeakComponents: Int = 0,
    val rejectedSmall: Int = 0,
    val rejectedLarge: Int = 0,
    val rejectedElongated: Int = 0,
    val rejectedShape: Int = 0,
    val rejectedContrast: Int = 0,
    val survivorCount: Int = 0,
    val status: String = "NO_BRIGHT_COMPONENT",
    val candidates: List<CandidateEvidence> = emptyList()
)

class BallTrackerEngine(private val screenWidth: Int, private val screenHeight: Int) {
    var roiRatio = RectF(0.41f, 0.30f, 0.59f, 0.75f)
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)
    var swingTriggerYRatio = 0.60f
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    var candidateCount = 0
        private set
    var candidateReport = CandidateStageReport()
        private set

    private data class Sample(val x: Float, val y: Float, val r: Float, val quality: Double, val source: String)
    private var previous: Mat? = null
    private var lastRegion: Rect? = null
    private var sceneUntil = 0L
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960.0).coerceIn(0.5, 3.0)

    fun processFrame(rgbaFrame: Mat, timestampMs: Long): BallDetectionResult? {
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
                candidateReport = CandidateStageReport(status = "SCENE_CHANGE")
                return null
            }

            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 155.0), Scalar(180.0, 105.0, 255.0), white)
            Imgproc.morphologyEx(white, white, Imgproc.MORPH_OPEN, kernel)

            // White segmentation is frame-local. Motion is retained only for cut detection;
            // intersecting white pixels with motion was dropping a visible ball between frames.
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
            var rejectedLarge = 0
            var rejectedElongated = 0
            var rejectedShape = 0
            var rejectedContrast = 0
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
                        val minArea = maxOf(2.0, 3.0 * scale * scale)
                        val maxArea = 260.0 * scale * scale
                        val aspect = maxOf(box.width, box.height).toDouble() / minOf(box.width, box.height).coerceAtLeast(1)
                        if (area < minArea) {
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
                                    score = roundness + minOf(contrast / 80.0, 1.0)
                                    val sample = Sample(left + center.x.toFloat(), top + center.y.toFloat(), radius[0], score, source)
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
                            outcome, reason, score))
                    } finally { points.release() }
                }
            }

            inspect(whiteContours, "BRIGHT")
            inspect(peakContours, "LOCAL_PEAK")
            val ranked = survivors.sortedByDescending { it.quality }.take(24)
            candidateCount = survivors.size
            val best = ranked.firstOrNull()
            val status = when {
                best != null -> "CURRENT_FRAME_CANDIDATE"
                whiteContours.isEmpty() && peakContours.isEmpty() -> "NO_BRIGHT_COMPONENT"
                else -> "CANDIDATES_REJECTED"
            }
            val selectedEvidence = if (best == null) evidence else evidence.map { item ->
                item.copy(selected = item.outcome == "SURVIVED" &&
                    hypot((item.x - best.x).toDouble(), (item.y - best.y).toDouble()) < 0.5)
            }
            candidateReport = CandidateStageReport(
                brightComponents = whiteContours.size,
                localPeakComponents = peakContours.size,
                rejectedSmall = rejectedSmall,
                rejectedLarge = rejectedLarge,
                rejectedElongated = rejectedElongated,
                rejectedShape = rejectedShape,
                rejectedContrast = rejectedContrast,
                survivorCount = survivors.size,
                status = status,
                candidates = selectedEvidence.sortedWith(
                    compareByDescending<CandidateEvidence> { it.selected }
                        .thenByDescending { it.outcome == "SURVIVED" }
                        .thenByDescending { it.score }
                ).take(20)
            )
            return best?.let {
                BallDetectionResult(it.x, it.y, it.r, false, it.x, it.y, false,
                    isPredicted = false, isCurrentFrameCandidate = true)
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
    }
    fun close() { reset(); kernel.release() }
}
