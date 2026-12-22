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

    private data class Sample(val t: Long, val x: Float, val y: Float, val r: Float, val quality: Double)
    private class Track(val points: MutableList<Sample>) {
        var misses = 0
        var confirmed = false
        fun last() = points.last()
        fun estimate(t: Long): Pair<Float, Float> {
            val b = last()
            val a = points.getOrNull(points.size - 2) ?: return b.x to b.y
            val dt = (b.t - a.t).coerceAtLeast(1).toFloat()
            val ahead = (t - b.t).coerceIn(0, 100).toFloat()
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
            if (changed > 0.48 || Core.mean(diff).`val`[0] > 32.0) {
                tracks.clear()
                locked = null
                sceneUntil = timestampMs + 300
            }
            sceneChanging = timestampMs < sceneUntil
            if (sceneChanging) return null

            Imgproc.dilate(motion, motion, kernel)
            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 155.0), Scalar(180.0, 105.0, 255.0), white)
            Core.bitwise_and(motion, white, mask)
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            val candidates = ArrayList<Sample>()
            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area < 3 * scale * scale || area > 700 * scale * scale) continue
                val box = Imgproc.boundingRect(contour)
                val aspect = maxOf(box.width, box.height).toDouble() / minOf(box.width, box.height).coerceAtLeast(1)
                if (aspect > 3.5) continue
                val points = MatOfPoint2f(*contour.toArray())
                try {
                    val perimeter = Imgproc.arcLength(points, true)
                    if (perimeter <= 0) continue
                    val roundness = 4 * PI * area / (perimeter * perimeter)
                    if (roundness < 0.25) continue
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
                    if (contrast < 3.0) continue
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
        tracks.removeAll { now - it.last().t > 100 || it.misses > 2 }
        val unused = candidates.toMutableList()
        // Give established tracks first access to nearby observations.
        val ordered = tracks.sortedWith(compareByDescending<Track> { it.confirmed }.thenByDescending { it.points.size })
        for (track in ordered) {
            val last = track.last()
            val dt = (now - last.t).coerceAtLeast(1).toDouble()
            val (px, py) = track.estimate(now)
            val gate = (if (track.points.size < 2) 55.0 else 18.0 + 0.9 * dt) * scale
            val match = unused.filter {
                it.y >= last.y - 8 * scale && it.r >= last.r * 0.55f && it.r <= last.r * 2.5f &&
                    hypot((it.x - px).toDouble(), (it.y - py).toDouble()) <= gate
            }.minByOrNull {
                hypot((it.x - px).toDouble(), (it.y - py).toDouble()) - 2 * it.quality
            }
            if (match == null) { track.misses++; continue }
            unused.remove(match)
            track.misses = 0
            track.points.add(match)
            while (track.points.size > 6) track.points.removeAt(0)
            track.confirmed = coherent(track.points)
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
        val gap = best?.takeIf { it.misses > 0 && now - it.last().t in 0..60 }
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
        val window = p.takeLast(3)
        val first = window.first()
        val last = window.last()
        val duration = (last.t - first.t).toDouble()
        val minTravel = maxOf(8 * scale, screenHeight * roiRatio.height() * 0.06)
        if (duration < 20 || duration > 240 || last.y - first.y < minTravel) return false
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
        if (last.r < first.r * 0.65f || last.r > first.r * 3.0f) return false
        return error <= maxOf(8 * scale, last.r * 2.0)
    }

    private fun result(track: Track, predicted: Boolean): BallDetectionResult {
        val first = track.points.first()
        val last = track.last()
        val dt = (last.t - first.t).coerceAtLeast(1).toFloat()
        val vx = (last.x - first.x) / dt
        val vy = (last.y - first.y) / dt
        val target = screenHeight * swingTriggerYRatio
        val time = if (vy > 0.03f) (target - last.y) / vy else Float.POSITIVE_INFINITY
        val px = last.x + vx * time.coerceIn(0f, 500f)
        val margin = last.r * 1.2f
        val strike = px in (screenWidth * strikeZoneRatio.left - margin)..(screenWidth * strikeZoneRatio.right + margin) &&
            last.y <= screenHeight * strikeZoneRatio.bottom + last.r * 2
        // Permit a short late window: a trajectory can become confirmed just after the line.
        // The service deliberately ignores strike classification in swing test mode.
        val trigger = !predicted && vy > 0.03f && time in -35f..(latencyOffsetMs + 40L).toFloat()
        return BallDetectionResult(last.x, last.y, last.r, strike, px, target, trigger, predicted)
    }

    fun reset() {
        tracks.clear()
        locked = null
        previous?.release()
        previous = null
        lastRegion = null
        sceneChanging = false
        sceneUntil = 0
        candidateCount = 0
    }
    fun close() { reset(); kernel.release() }
}
