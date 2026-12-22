package com.example.linetracker

import android.content.Context
import android.graphics.RectF
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.abs

data class BallDetectionResult(
    val x: Float, val y: Float, val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float, val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean, val isPredicted: Boolean = false
)

class BallTrackerEngine(context: Context, private val screenWidth: Int, private val screenHeight: Int) {
    var roiRatio = RectF(0.41f, 0.30f, 0.59f, 0.75f)
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)
    var swingTriggerYRatio = 0.60f
    var latencyOffsetMs = 70L
    var sceneChanging = false
        private set
    var candidateCount = 0
        private set
    var aiCandidateCount = 0
        private set
    var pitchId = 0L
        private set
    var pitchState = "WAIT_RELEASE"
        private set
    var ballConfidence = 0f
        private set
    val modelReady get() = classifier.ready

    private val classifier = BallPatchClassifier(context)
    private data class Sample(val t: Long, val x: Float, val y: Float, val r: Float, val score: Float, val moving: Boolean)
    private class Track(val points: MutableList<Sample>) {
        fun last() = points.last()
        fun estimate(now: Long): Pair<Float, Float> {
            val b = last()
            val a = points.getOrNull(points.size - 2) ?: return b.x to b.y
            val dt = (b.t - a.t).coerceAtLeast(1).toFloat()
            val ms = (now - b.t).coerceIn(0L, 180L).toFloat()
            return b.x + (b.x - a.x) * ms / dt to b.y + (b.y - a.y) * ms / dt
        }
    }
    private data class Blob(val x: Float, val y: Float, val r: Float, val moving: Boolean, val quality: Float)
    private val seeking = mutableListOf<Track>()
    private var locked: Track? = null
    private var flightStarted = 0L
    private var rearmAt = 0L
    private var previous: Mat? = null
    private var older: Mat? = null
    private var olderAt = 0L
    private var lastRegion: Rect? = null
    private var sceneUntil = 0L
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))
    private val scale = (screenWidth / 960f).coerceIn(0.5f, 3f)
    private var pixels = ByteArray(0)

    fun processFrame(rgbaFrame: Mat, timestampMs: Long): BallDetectionResult? {
        candidateCount = 0
        aiCandidateCount = 0
        ballConfidence = 0f
        if (!classifier.ready) { pitchState = "MODEL_ERROR"; return null }
        val left = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * roiRatio.width()).toInt().coerceIn(1, screenWidth - left)
        val height = (screenHeight * roiRatio.height()).toInt().coerceIn(1, screenHeight - top)
        val region = Rect(left, top, width, height)
        if (left + width > rgbaFrame.cols() || top + height > rgbaFrame.rows()) return null
        val roi = Mat(rgbaFrame, region)
        val gray = Mat()
        val diff = Mat()
        val longDiff = Mat()
        val motion = Mat()
        val rgb = Mat()
        val hsv = Mat()
        val white = Mat()
        val split = Mat()
        try {
            Imgproc.cvtColor(roi, gray, Imgproc.COLOR_RGBA2GRAY)
            val old = previous
            if (old == null || lastRegion != region) {
                reset()
                previous = gray.clone()
                older = gray.clone()
                olderAt = timestampMs
                lastRegion = region
                return null
            }
            Core.absdiff(gray, old, diff)
            gray.copyTo(old)
            Imgproc.threshold(diff, motion, 16.0, 255.0, Imgproc.THRESH_BINARY)
            val changed = Core.countNonZero(motion).toDouble() / (width.toDouble() * height)
            if (changed > 0.48 || Core.mean(diff).`val`[0] > 32.0) {
                clearPitch(timestampMs + 300)
                sceneUntil = timestampMs + 300
                older?.let { gray.copyTo(it) }
                olderAt = timestampMs
            }
            sceneChanging = timestampMs < sceneUntil
            if (sceneChanging) { pitchState = "SCENE_CHANGE"; return null }
            // Compare also with an older frame: small early balls often barely move frame to frame.
            older?.let {
                Core.absdiff(gray, it, longDiff)
                Core.max(diff, longDiff, diff)
                if (timestampMs - olderAt >= 100) { gray.copyTo(it); olderAt = timestampMs }
            }
            Imgproc.threshold(diff, motion, 9.0, 255.0, Imgproc.THRESH_BINARY)
            Imgproc.dilate(motion, motion, kernel)

            if (locked != null && (timestampMs - flightStarted > 1600L ||
                        timestampMs - locked!!.last().t > 180L)) {
                clearPitch(maxOf(timestampMs + 180L, flightStarted + 1100L))
            }
            if (timestampMs < rearmAt) { pitchState = "REARM"; return null }
            pitchState = if (locked == null) "WAIT_RELEASE" else "FLIGHT"

            Imgproc.cvtColor(roi, rgb, Imgproc.COLOR_RGBA2RGB)
            Imgproc.cvtColor(rgb, hsv, Imgproc.COLOR_RGB2HSV)
            Core.inRange(hsv, Scalar(0.0, 0.0, 145.0), Scalar(180.0, 105.0, 255.0), white)
            val blobs = ArrayList<Blob>()
            // Full bright components preserve the true ball shape; motion-only components
            // provide a second chance when the ball overlaps the pitcher.
            collect(white, gray, motion, region, timestampMs, blobs)
            if (locked != null) {
                Core.bitwise_and(motion, white, split)
                collect(split, gray, motion, region, timestampMs, blobs)
            }
            candidateCount = blobs.size
            if (pixels.size != width * height * 4) pixels = ByteArray(width * height * 4)
            val count = roi.get(0, 0, pixels)
            if (count != pixels.size) {
                val row = ByteArray(width * 4)
                for (yy in 0 until height) {
                    if (roi.get(yy, 0, row) != row.size) return null
                    row.copyInto(pixels, yy * row.size)
                }
            }
            val candidates = ArrayList<Sample>()
            val current = locked
            val sorted = if (current == null) blobs.sortedByDescending { it.quality } else {
                val (px, py) = current.estimate(timestampMs)
                blobs.sortedBy { hypot((it.x - px).toDouble(), (it.y - py).toDouble()) }
            }
            for (b in sorted.take(if (current == null) 16 else 24)) {
                val confidence = classifier.score(pixels, width, height, b.x - left, b.y - top, b.r)
                if (confidence < if (current == null) 0.55f else 0.50f) continue
                candidates.add(Sample(timestampMs, b.x, b.y, b.r, confidence, b.moving))
            }
            aiCandidateCount = candidates.size
            return associate(candidates, timestampMs)
        } finally {
            roi.release(); gray.release(); diff.release(); longDiff.release(); motion.release()
            rgb.release(); hsv.release(); white.release(); split.release()
        }
    }

    // Start tracks only in the release band ABOVE the strike zone, not on the torso.
    private fun inReleaseBand(x: Float, y: Float, r: Float): Boolean {
        val zw = screenWidth * strikeZoneRatio.width()
        val zh = screenHeight * strikeZoneRatio.height()
        val zt = screenHeight * strikeZoneRatio.top
        val zc = screenWidth * strikeZoneRatio.centerX()
        return abs(x - zc) <= zw * 0.78f &&
            y in (zt - zh * 0.75f)..(zt - zh * 0.10f) && r <= zw * 0.075f
    }

    private fun collect(mask: Mat, gray: Mat, motion: Mat, region: Rect, now: Long, blobs: MutableList<Blob>) {
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
            for (contour in contours) {
                val box = Imgproc.boundingRect(contour)
                val maxDim = maxOf(box.width, box.height)
                val minDim = minOf(box.width, box.height)
                if (box.area() < maxOf(3.0, 0.8 * scale * scale) || maxDim > 90 * scale ||
                    maxDim.toFloat() / minDim.coerceAtLeast(1) > 5f) continue
                val x = region.x + box.x + (box.width - 1) * 0.5f
                val y = region.y + box.y + (box.height - 1) * 0.5f
                val r = (hypot(box.width.toDouble(), box.height.toDouble()) * 0.43).toFloat().coerceAtLeast(2f)
                val lock = locked
                if (lock == null) {
                    if (!inReleaseBand(x, y, r)) continue
                } else if (!nearTrack(lock, x, y, r, now)) continue
                if (blobs.any { hypot((it.x - x).toDouble(), (it.y - y).toDouble()) < maxOf(2f, r * 0.4f) && abs(it.r-r) < r * 0.4f }) continue
                val patch = Mat(gray, box)
                val movingPatch = Mat(motion, box)
                val pad = maxOf(2, r.toInt())
                val x0 = (box.x-pad).coerceAtLeast(0); val y0 = (box.y-pad).coerceAtLeast(0)
                val x1 = (box.x+box.width+pad).coerceAtMost(region.width)
                val y1 = (box.y+box.height+pad).coerceAtMost(region.height)
                val surround = Mat(gray, Rect(x0,y0,x1-x0,y1-y0))
                val brightness: Double
                val contrast: Double
                val moved: Boolean
                try {
                    brightness = Core.mean(patch).`val`[0]
                    contrast = brightness - Core.mean(surround).`val`[0]
                    moved = Core.countNonZero(movingPatch) >= maxOf(1.0, box.area() * 0.06)
                } finally { patch.release(); movingPatch.release(); surround.release() }
                // Launch must be a small isolated bright object, not a white uniform edge.
                if (lock == null && (contrast < 12.0 || brightness < 145.0)) continue
                if (lock == null && !moved && seeking.none { nearTrack(it,x,y,r,now) }) continue
                if (lock != null && contrast < 1.5) continue
                blobs.add(Blob(x,y,r,moved,(contrast / 100.0 + if (moved) 0.5 else 0.0).toFloat()))
            }
        } finally { contours.forEach { it.release() }; hierarchy.release() }
    }

    private fun nearTrack(track: Track, x: Float, y: Float, r: Float, now: Long): Boolean {
        val last = track.last()
        val dt = (now - last.t).coerceAtLeast(1L)
        if (r < last.r * 0.42f || r > last.r * 3.0f) return false
        val (px,py) = track.estimate(now)
        val gate = maxOf(8f * scale, last.r * 2.8f) + dt * 0.45f * scale
        return hypot((x-px).toDouble(),(y-py).toDouble()) <= gate
    }

    private fun match(track: Track, candidates: List<Sample>, now: Long): Sample? {
        val (px,py) = track.estimate(now)
        return candidates.filter { nearTrack(track,it.x,it.y,it.r,now) }.minByOrNull {
            hypot((it.x-px).toDouble(),(it.y-py).toDouble()) / maxOf(3f,track.last().r) -
                it.score * 2.0 + abs(kotlin.math.ln((it.r / track.last().r).toDouble())) * 0.7
        }
    }
    private fun add(track: Track, sample: Sample) {
        track.points.add(sample)
        while (track.points.size > 8) track.points.removeAt(0)
    }

    private fun associate(candidates: List<Sample>, now: Long): BallDetectionResult? {
        locked?.let { track ->
            val next = match(track,candidates,now)
            if (next != null) {
                add(track,next)
                ballConfidence = next.score
                return result(track)
            }
            // Preserve identity when briefly obscured, but never swing on extrapolation.
            if (now - track.last().t <= 100L) {
                val (x,y) = track.estimate(now)
                ballConfidence = track.last().score
                return BallDetectionResult(x,y,track.last().r,false,x,y,false,true)
            }
            return null
        }
        seeking.removeAll { now-it.last().t > 140L }
        val unused = candidates.toMutableList()
        for (track in seeking.sortedByDescending { it.points.size }) {
            val next = match(track,unused,now) ?: continue
            unused.remove(next)
            add(track,next)
            val first = track.points.first()
            val elapsed = next.t-first.t
            val distance = hypot((next.x-first.x).toDouble(),(next.y-first.y).toDouble())
            val growth = next.r > first.r * 1.05f
            // Two separate observations of an isolated AI-verified object in the release band.
            // Allow early horizontal/upward flight, rather than demanding a large downward jump.
            if (track.points.size >= 2 && elapsed in 15L..160L &&
                track.points.any { it.moving } &&
                (distance >= 0.6f * scale || growth) && next.r >= first.r * 0.65f) {
                locked = track
                flightStarted = first.t
                pitchId++
                pitchState = "FLIGHT"
                seeking.clear()
                ballConfidence = next.score
                return result(track)
            }
        }
        for (sample in unused.filter { it.moving }.sortedByDescending { it.score }.take((6-seeking.size).coerceAtLeast(0))) {
            seeking.add(Track(mutableListOf(sample)))
        }
        if (seeking.isNotEmpty()) pitchState = "VERIFY_RELEASE"
        return null
    }

    private fun result(track: Track): BallDetectionResult {
        val first = track.points.first()
        val last = track.last()
        val dt = (last.t-first.t).coerceAtLeast(1L).toFloat()
        val vx = (last.x-first.x)/dt
        val vy = (last.y-first.y)/dt
        val target = screenHeight*swingTriggerYRatio
        val time = if (vy>0.03f) ((target-last.y)/vy).coerceIn(0f,500f) else 0f
        val px = last.x+vx*time
        val margin = last.r*0.25f
        val strike = last.x in (screenWidth*strikeZoneRatio.left+margin)..(screenWidth*strikeZoneRatio.right-margin) &&
            last.y in (screenHeight*strikeZoneRatio.top+margin)..(screenHeight*strikeZoneRatio.bottom-margin)
        return BallDetectionResult(last.x,last.y,last.r,strike,px,target,strike,false)
    }

    private fun clearPitch(until: Long) {
        seeking.clear()
        locked = null
        flightStarted = 0L
        rearmAt = until
    }
    fun reset() {
        clearPitch(0L)
        previous?.release(); previous = null
        older?.release(); older = null
        lastRegion = null
        sceneChanging = false
        sceneUntil = 0L
        pitchState = "WAIT_RELEASE"
    }
    fun close() { reset(); kernel.release() }
}
