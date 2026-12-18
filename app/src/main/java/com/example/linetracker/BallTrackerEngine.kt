package com.example.linetracker

import android.graphics.RectF
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.hypot

data class BallDetectionResult(
    val x: Float,
    val y: Float,
    val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float,
    val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean,
    val isPredicted: Boolean = false
)

class BallTrackerEngine(private val screenWidth: Int, private val screenHeight: Int) {
    var roiRatio = RectF(0.41f, 0.30f, 0.59f, 0.75f)
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)
    var swingTriggerYRatio = 0.60f
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    private var sceneUntil = 0L
    private var previous: Mat? = null
    private data class PointSample(val t: Long, val x: Float, val y: Float, val r: Float, val shape: Double)
    private val track = ArrayDeque<PointSample>()
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960.0).coerceIn(0.5, 3.0)

    fun processFrame(rgbaFrame: Mat, timestampMs: Long): BallDetectionResult? {
        val left = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * roiRatio.width()).toInt().coerceIn(1, screenWidth - left)
        val height = (screenHeight * roiRatio.height()).toInt().coerceIn(1, screenHeight - top)
        if (left + width > rgbaFrame.cols() || top + height > rgbaFrame.rows()) return null

        val roi = Mat(rgbaFrame, Rect(left, top, width, height))
        val gray = Mat()
        val diff = Mat()
        val motion = Mat()
        val rgb = Mat()
        val hsv = Mat()
        val white = Mat()
        val combined = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(3.0, 3.0), 0.0)
            val old = previous
            if (old == null || old.rows() != gray.rows() || old.cols() != gray.cols()) {
                previous?.release()
                previous = gray.clone()
                track.clear()
                return null
            }
            Core.absdiff(gray, old, diff)
            gray.copyTo(old)

            // Discard camera cuts and broad screen transitions.
            Imgproc.threshold(diff, motion, 18.0, 255.0, Imgproc.THRESH_BINARY)
            val changed = Core.countNonZero(motion).toDouble() / (width.toDouble() * height)
            if (changed > 0.48 || Core.mean(diff).`val`[0] > 32.0) {
                track.clear()
                sceneUntil = timestampMs + 300
                sceneChanging = true
                return null
            }
            sceneChanging = timestampMs < sceneUntil
            if (sceneChanging) return null

            // Expand motion support to retain a small moving object's full outline.
            Imgproc.dilate(motion, motion, kernel)
            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 155.0), Scalar(180.0, 105.0, 255.0), white)
            Core.bitwise_and(motion, white, combined)
            // Avoid erosion of tiny balls.
            Imgproc.findContours(combined, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val candidates = ArrayList<PointSample>()
            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                if (area < 3.0 * scale * scale || area > 1200.0 * scale * scale) continue
                val points = MatOfPoint2f(*contour.toArray())
                try {
                    val perimeter = Imgproc.arcLength(points, true)
                    if (perimeter <= 0) continue
                    val roundness = 4.0 * PI * area / (perimeter * perimeter)
                    if (roundness < 0.28) continue
                    val bounds = Imgproc.boundingRect(contour)
                    val aspect = maxOf(bounds.width, bounds.height).toDouble() / minOf(bounds.width, bounds.height).coerceAtLeast(1)
                    if (aspect > 4.0) continue
                    val center = Point()
                    val radius = FloatArray(1)
                    Imgproc.minEnclosingCircle(points, center, radius)
                    candidates.add(PointSample(timestampMs, left + center.x.toFloat(), top + center.y.toFloat(), radius[0], roundness))
                } finally { points.release() }
            }
            val last = track.peekLast()
            if (last != null && timestampMs - last.t > 180) track.clear()
            val anchor = track.peekLast()
            val prior = if (track.size >= 2) track.elementAt(track.size - 2) else null
            val dt = if (anchor != null) (timestampMs - anchor.t).coerceAtLeast(1).toFloat() else 1f
            val priorDt = if (anchor != null && prior != null) (anchor.t - prior.t).coerceAtLeast(1).toFloat() else 1f
            val predictedX = if (anchor != null && prior != null) anchor.x + (anchor.x - prior.x) / priorDt * dt else anchor?.x ?: 0f
            val predictedY = if (anchor != null && prior != null) anchor.y + (anchor.y - prior.y) / priorDt * dt else anchor?.y ?: 0f
            val gate = ((25.0 + dt * 1.5) * scale).coerceAtMost(220.0 * scale)
            val chosen = if (anchor == null) {
                candidates.maxByOrNull { it.shape }
            } else {
                candidates.filter {
                    hypot((it.x - predictedX).toDouble(), (it.y - predictedY).toDouble()) <= gate &&
                        it.y >= anchor.y - 12 * scale &&
                        it.r >= anchor.r * 0.55f && it.r <= anchor.r * 2.5f
                }.minByOrNull {
                    hypot((it.x - predictedX).toDouble(), (it.y - predictedY).toDouble()) - 4 * it.shape
                }
            }
            if (chosen == null) {
                // Preserve a confirmed track briefly across missed frames.
                // Predictions are display-only and can never trigger a tap.
                if (anchor != null && prior != null && track.size >= 3) {
                    val age = timestampMs - anchor.t
                    val span = anchor.t - prior.t
                    if (age in 0..100 && span in 1..120) {
                        val x = anchor.x + (anchor.x - prior.x) * age.toFloat() / span
                        val y = anchor.y + (anchor.y - prior.y) * age.toFloat() / span
                        if (x >= left && x < left + width && y >= top && y < top + height) {
                            return BallDetectionResult(x, y, anchor.r, false, x, y, false, true)
                        }
                    }
                }
                if (anchor != null && timestampMs - anchor.t > 100) track.clear()
                return null
            }
            track.addLast(chosen)
            while (track.size > 6) track.removeFirst()
            // Require coherent movement across three observations.
            if (track.size < 3) return null
            val a = track.elementAt(track.size - 3)
            val b = track.elementAt(track.size - 2)
            val ux = (b.x - a.x).toDouble()
            val uy = (b.y - a.y).toDouble()
            val vxStep = (chosen.x - b.x).toDouble()
            val vyStep = (chosen.y - b.y).toDouble()
            val uLength = hypot(ux, uy)
            val vLength = hypot(vxStep, vyStep)
            val displacement = hypot((chosen.x - a.x).toDouble(), (chosen.y - a.y).toDouble())
            val agreement = (ux * vxStep + uy * vyStep) / (uLength * vLength).coerceAtLeast(0.001)
            if (uLength < scale || vLength < scale || displacement < maxOf(4 * scale, chosen.r * 0.7) ||
                agreement < 0.55 || chosen.y <= a.y) {
                track.clear()
                track.addLast(chosen)
                return null
            }
            val first = track.first
            val elapsed = (chosen.t - first.t).coerceAtLeast(1).toFloat()
            val vx = (chosen.x - first.x) / elapsed
            val vy = (chosen.y - first.y) / elapsed
            if (vy <= 0.03f) return null
            val targetY = screenHeight * swingTriggerYRatio
            val time = ((targetY - chosen.y) / vy).coerceIn(0f, 500f)
            val predictedXAtTarget = chosen.x + vx * time
            val margin = chosen.r * 1.2f
            val strike = predictedXAtTarget in
                (screenWidth * strikeZoneRatio.left - margin)..(screenWidth * strikeZoneRatio.right + margin) &&
                chosen.y <= screenHeight * strikeZoneRatio.bottom + chosen.r * 2
            val trigger = chosen.y < targetY && chosen.y + vy * latencyOffsetMs >= targetY
            return BallDetectionResult(chosen.x, chosen.y, chosen.r, strike, predictedXAtTarget, targetY, trigger)
        } finally {
            contours.forEach { it.release() }
            roi.release(); gray.release(); diff.release(); motion.release(); rgb.release()
            hsv.release(); white.release(); combined.release(); hierarchy.release()
        }
    }

    fun reset() {
        track.clear()
        sceneChanging = false
        sceneUntil = 0
        previous?.release()
        previous = null
    }

    fun close() { reset(); kernel.release() }
}
