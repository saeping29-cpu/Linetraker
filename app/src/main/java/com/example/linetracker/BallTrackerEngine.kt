package com.example.linetracker

import android.graphics.RectF
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.hypot

data class BallDetectionResult(
    val x: Float, val y: Float, val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float, val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean, val isPredicted: Boolean = false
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

    private data class Sample(
        val t: Long,
        val x: Float,
        val y: Float,
        val r: Float,
        val quality: Double,
        val isReleaseZone: Boolean
    )

    private class Track(val points: MutableList<Sample>) {
        var misses = 0
        var confirmed = false
        var lastObservedAt: Long = points.last().t
        var swung = false

        fun last() = points.last()

        fun velocity(): Pair<Float, Float> {
            val n = points.size
            if (n < 2) return 0f to 0f
            val b = points[n - 1]
            val a = points[n - 2]
            val dt = (b.t - a.t).coerceAtLeast(1L).toFloat()
            return ((b.x - a.x) / dt) to ((b.y - a.y) / dt)
        }

        fun estimate(t: Long): Pair<Float, Float> {
            val n = points.size
            val b = points[n - 1]
            if (n < 2) return b.x to b.y
            val a = points[n - 2]
            val dt2 = (b.t - a.t).coerceAtLeast(1L).toFloat()
            val vx2 = (b.x - a.x) / dt2
            val vy2 = (b.y - a.y) / dt2
            val ahead = (t - b.t).coerceIn(0L, 180L).toFloat()

            if (n >= 3) {
                val p0 = points[n - 3]
                val dt1 = (a.t - p0.t).coerceAtLeast(1L).toFloat()
                val vx1 = (a.x - p0.x) / dt1
                val vy1 = (a.y - p0.y) / dt1
                val midDt = ((dt1 + dt2) * 0.5f).coerceAtLeast(1f)
                val ax = ((vx2 - vx1) / midDt).coerceIn(-0.02f, 0.02f)
                val ay = ((vy2 - vy1) / midDt).coerceIn(0f, 0.04f)
                val px = b.x + vx2 * ahead + 0.5f * ax * ahead * ahead
                val py = b.y + vy2 * ahead + 0.5f * ay * ahead * ahead
                return px to py
            }
            return (b.x + vx2 * ahead) to (b.y + vy2 * ahead)
        }
    }

    private val tracks = mutableListOf<Track>()
    private var locked: Track? = null
    private var previous: Mat? = null
    private var bgFloat: Mat? = null
    private var lastRegion: Rect? = null
    private var sceneUntil = 0L

    // Reusable work buffers to avoid per-frame JNI/GC spikes
    private val gray = Mat()
    private val bgGray = Mat()
    private val diffPrev = Mat()
    private val diffBg = Mat()
    private val motionPrev = Mat()
    private val motionBg = Mat()
    private val motion = Mat()
    private val invMotion = Mat()
    private val rgb = Mat()
    private val hsv = Mat()
    private val white = Mat()
    private val mask = Mat()
    private val hierarchy = Mat()

    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960.0).coerceIn(0.5, 3.0)

    fun processFrame(rgbaFrame: Mat, timestampMs: Long): BallDetectionResult? {
        val left = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * roiRatio.width()).toInt().coerceIn(1, screenWidth - left)
        val height = (screenHeight * roiRatio.height()).toInt().coerceIn(1, screenHeight - top)
        val region = Rect(left, top, width, height)
        if (left + width > rgbaFrame.cols() || top + height > rgbaFrame.rows()) return null

        val roi = Mat(rgbaFrame, region)
        val contours = ArrayList<MatOfPoint>()
        candidateCount = 0

        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), 0.0)

            val old = previous
            val bg = bgFloat
            if (old == null || bg == null || lastRegion != region || old.rows() != gray.rows() || old.cols() != gray.cols()) {
                reset()
                previous = gray.clone()
                bgFloat = Mat().also { gray.convertTo(it, CvType.CV_32F) }
                lastRegion = region
                return null
            }

            // 1. Frame-to-frame diff (captures fast streak) & background diff (captures hovering release ball)
            Core.absdiff(gray, old, diffPrev)
            bg.convertTo(bgGray, CvType.CV_8U)
            Core.absdiff(gray, bgGray, diffBg)
            gray.copyTo(old)

            Imgproc.threshold(diffPrev, motionPrev, 18.0, 255.0, Imgproc.THRESH_BINARY)
            Imgproc.threshold(diffBg, motionBg, 22.0, 255.0, Imgproc.THRESH_BINARY)

            // 2. Scene cut detection with realistic thresholds + cooldown
            val changed = Core.countNonZero(motionPrev).toDouble() / (width.toDouble() * height)
            val meanDiff = Core.mean(diffPrev).`val`[0]
            if (changed > 0.34 || meanDiff > 30.0) {
                tracks.clear()
                locked = null
                gray.convertTo(bg, CvType.CV_32F)
                sceneUntil = timestampMs + 260L
            }
            sceneChanging = timestampMs < sceneUntil
            if (sceneChanging) {
                gray.convertTo(bg, CvType.CV_32F)
                return null
            }

            // Combine frame motion and background foreground, then update background only on static pixels
            Core.bitwise_or(motionPrev, motionBg, motion)
            if (locked == null) {
                Core.bitwise_not(motion, invMotion)
                Imgproc.accumulateWeighted(gray, bg, 0.08, invMotion)
            }

            Imgproc.dilate(motion, motion, kernel)

            // 3. Pure-white HSV filter to eliminate dirt, grass, and translucent red zone overlays
            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 180.0), Scalar(180.0, 80.0, 255.0), white)
            Core.bitwise_and(motion, white, mask)

            // Preserve white ball candidates around active track predictions
            for (track in tracks) {
                if (timestampMs - track.last().t > 140L || track.points.size < 2) continue
                val (px, py) = track.estimate(timestampMs)
                val cx = (px - left).toInt()
                val cy = (py - top).toInt()
                if (cx !in 0 until width || cy !in 0 until height) continue
                val radius = (track.last().r * 2.5f + 12f * scale.toFloat()).toInt().coerceIn(8, 44)
                val x0 = (cx - radius).coerceAtLeast(0)
                val y0 = (cy - radius).coerceAtLeast(0)
                val x1 = (cx + radius + 1).coerceAtMost(width)
                val y1 = (cy + radius + 1).coerceAtMost(height)
                val patch = Rect(x0, y0, x1 - x0, y1 - y0)
                val localWhite = Mat(white, patch)
                val localMask = Mat(mask, patch)
                try {
                    Core.bitwise_or(localMask, localWhite, localMask)
                } finally {
                    localWhite.release()
                    localMask.release()
                }
            }

            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val candidates = ArrayList<Sample>()

            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                val box = Imgproc.boundingRect(contour)
                val relY = (box.y + box.height * 0.5) / height.toDouble()
                val relX = (box.x + box.width * 0.5) / width.toDouble()
                val isLowerZone = relY >= 0.55

                val minArea = (if (isLowerZone) 4.0 else 2.0) * scale * scale
                val maxArea = (if (isLowerZone) 520.0 else 220.0) * scale * scale
                if (area < minArea || area > maxArea) continue

                val aspect = maxOf(box.width, box.height).toDouble() / minOf(box.width, box.height).coerceAtLeast(1)
                val maxAspect = if (isLowerZone) 4.5 else 2.1
                if (aspect > maxAspect) continue

                val points = MatOfPoint2f(*contour.toArray())
                try {
                    val perimeter = Imgproc.arcLength(points, true)
                    if (perimeter <= 0.0) continue
                    val roundness = 4.0 * PI * area / (perimeter * perimeter)
                    val minRoundness = if (isLowerZone) 0.20 else 0.44
                    if (roundness < minRoundness) continue

                    val center = Point()
                    val radius = FloatArray(1)
                    Imgproc.minEnclosingCircle(points, center, radius)

                    // For stretched comet-tail motion blur in the lower zone, anchor to the leading (bottom) edge
                    var detX = center.x
                    var detY = center.y
                    var effRadius = radius[0]
                    if (isLowerZone && box.height > box.width * 1.35) {
                        effRadius = (box.width * 0.5f).coerceAtLeast(3f * scale.toFloat())
                        detX = box.x + box.width * 0.5
                        detY = (box.y + box.height - effRadius.toDouble()).coerceAtLeast(box.y + box.height * 0.5)
                    }

                    // Local contrast & batter's-eye dark background bonus
                    val pad = maxOf(3, (effRadius * 1.8f).toInt())
                    val x0 = (box.x - pad).coerceAtLeast(0)
                    val y0 = (box.y - pad).coerceAtLeast(0)
                    val x1 = (box.x + box.width + pad).coerceAtMost(width)
                    val y1 = (box.y + box.height + pad).coerceAtMost(height)
                    val surround = Mat(gray, Rect(x0, y0, x1 - x0, y1 - y0))
                    val core = Mat(gray, box)
                    val (contrast, surroundMean) = try {
                        val cMean = Core.mean(core).`val`[0]
                        val sMean = Core.mean(surround).`val`[0]
                        (cMean - sMean) to sMean
                    } finally {
                        core.release()
                        surround.release()
                    }
                    if (contrast < 10.0) continue

                    val darkBgBonus = if (!isLowerZone && surroundMean < 115.0) 0.45 else 0.0
                    val quality = roundness + minOf(contrast / 70.0, 1.0) + darkBgBonus
                    val isReleaseZone = relX in 0.18..0.82 && relY in 0.04..0.54

                    candidates.add(
                        Sample(
                            t = timestampMs,
                            x = left + detX.toFloat(),
                            y = top + detY.toFloat(),
                            r = effRadius,
                            quality = quality,
                            isReleaseZone = isReleaseZone
                        )
                    )
                } finally {
                    points.release()
                }
            }

            candidateCount = candidates.size
            return associate(candidates.sortedByDescending { it.quality }.take(24), timestampMs, region)
        } finally {
            contours.forEach { it.release() }
            roi.release()
        }
    }

    private fun associate(candidates: List<Sample>, now: Long, region: Rect): BallDetectionResult? {
        tracks.removeAll {
            now - it.lastObservedAt > (if (it.confirmed) 160L else 110L) ||
                it.misses > (if (it.confirmed) 5 else 2)
        }

        val unused = candidates.toMutableList()
        val ordered = tracks.sortedWith(
            compareByDescending<Track> { it.confirmed }
                .thenByDescending { it.points.size }
                .thenByDescending { it.last().quality }
        )

        for (track in ordered) {
            val last = track.last()
            val dt = (now - last.t).coerceAtLeast(1L).toDouble()
            val (px, py) = track.estimate(now)
            val (_, vy) = track.velocity()

            // Dynamic gate: tight during hover/release, wider during high-speed drop
            val baseGate = if (track.points.size < 2) 26.0 else (16.0 + (0.65 + vy.coerceAtLeast(0f) * 0.4) * dt)
            val gate = baseGate * scale

            val match = unused.filter {
                it.y >= last.y - 4.0 * scale &&
                    it.r >= last.r * 0.50f &&
                    it.r <= last.r * 2.8f &&
                    hypot((it.x - px).toDouble(), (it.y - py).toDouble()) <= gate
            }.minByOrNull {
                hypot((it.x - px).toDouble(), (it.y - py).toDouble()) - 2.5 * it.quality
            }

            if (match == null) {
                track.misses++
                continue
            }

            unused.remove(match)
            track.misses = 0
            track.lastObservedAt = now
            track.points.add(match)
            while (track.points.size > 7) track.points.removeAt(0)
            track.confirmed = track.confirmed || coherent(track.points)
        }

        // Only spawn new tracks inside the pitcher release/flight zone to prevent edge/UI starvation
        val spawnable = unused.filter { it.isReleaseZone }
        for (sample in spawnable.take((16 - tracks.size).coerceAtLeast(0))) {
            tracks.add(Track(mutableListOf(sample)))
        }

        if (locked !in tracks || locked?.confirmed != true) locked = null
        if (locked == null) {
            locked = tracks.filter { it.confirmed && it.misses == 0 }
                .maxByOrNull { it.points.size * 3.0 + it.points.last().quality }
        }

        val best = locked
        if (best != null && best.misses == 0) return result(best, false)

        val gap = best?.takeIf { it.misses in 1..4 && now - it.lastObservedAt in 1L..130L }
        if (gap != null) {
            val (x, y) = gap.estimate(now)
            if (region.contains(Point(x.toDouble(), y.toDouble()))) {
                return BallDetectionResult(x, y, gap.last().r, false, x, y, false, true)
            }
        }
        return null
    }

    private fun coherent(p: List<Sample>): Boolean {
        if (p.size < 3) return false
        val window = p.takeLast(4)
        val first = window.first()
        val last = window.last()
        val duration = (last.t - first.t).toDouble()
        if (duration < 25.0 || duration > 220.0) return false

        // Monotonic downward motion (allows near-zero dy during initial camera-axis flight)
        for (i in 1 until window.size) {
            val a = window[i - 1]
            val b = window[i]
            if (b.t <= a.t || b.y < a.y - 2.5 * scale) return false
        }

        if (last.r < first.r * 0.65f || last.r > first.r * 2.8f) return false

        // Either clear downward travel OR stable high-contrast ball hovering in batter's eye
        val totalDy = last.y - first.y
        val avgQuality = window.map { it.quality }.average()
        val isHoveringBall = first.isReleaseZone && avgQuality >= 1.35 && totalDy >= -1.0 * scale
        val isMovingBall = totalDy >= 4.0 * scale

        if (!isHoveringBall && !isMovingBall) return false

        // Smoothness check allowing perspective acceleration (quadratic/stepwise consistency)
        if (window.size >= 3) {
            val p0 = window[window.size - 3]
            val p1 = window[window.size - 2]
            val p2 = window[window.size - 1]
            val dt1 = (p1.t - p0.t).coerceAtLeast(1L).toDouble()
            val dt2 = (p2.t - p1.t).coerceAtLeast(1L).toDouble()
            val predX = p1.x + ((p1.x - p0.x) / dt1) * dt2
            val predY = p1.y + ((p1.y - p0.y) / dt1) * dt2
            val stepErr = hypot(p2.x - predX, p2.y - predY)
            if (stepErr > maxOf(12.0 * scale, p2.r * 2.4)) return false
        }
        return true
    }

    private fun result(track: Track, predicted: Boolean): BallDetectionResult {
        val last = track.last()
        val (_, vy) = track.velocity()
        val zoneLeft = screenWidth * strikeZoneRatio.left
        val zoneRight = screenWidth * strikeZoneRatio.right
        val zoneTop = screenHeight * strikeZoneRatio.top
        val zoneBottom = screenHeight * strikeZoneRatio.bottom
        val margin = last.r * 0.6f
        val aheadMs = latencyOffsetMs.coerceIn(0L, 120L).toFloat()
        val (futureX, futureY) = track.estimate(last.t + aheadMs.toLong())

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
        tracks.clear()
        locked = null
        previous?.release()
        previous = null
        bgFloat?.release()
        bgFloat = null
        lastRegion = null
        sceneChanging = false
        sceneUntil = 0L
        candidateCount = 0
    }

    fun close() {
        reset()
        kernel.release()
        gray.release()
        bgGray.release()
        diffPrev.release()
        diffBg.release()
        motionPrev.release()
        motionBg.release()
        motion.release()
        invMotion.release()
        rgb.release()
        hsv.release()
        white.release()
        mask.release()
        hierarchy.release()
    }
}
