package com.example.linetracker

import android.media.Image
import kotlin.math.abs

/** Gates tracking to the short pitch window opened by the game's central red/blue zone UI. */
class BattingScreenDetector {
    private val pitchWindowDurationMs = 1_800L
    data class Scene(
        val cameraState: String,
        val cut: Boolean,
        val zoneUiVisible: Boolean,
        val pitchWindowStarted: Boolean,
        val pitchWindowActive: Boolean,
        val coloredCells: Int,
        val changed: Int
    )

    private val prior = IntArray(96)
    private var initialized = false
    private var zoneSeen = false
    private var previousZoneVisible = false
    private var visibleFrames = 0
    private var pitchWindowUntilMs = 0L

    fun reset() {
        prior.fill(0)
        initialized = false
        zoneSeen = false
        previousZoneVisible = false
        visibleFrames = 0
        pitchWindowUntilMs = 0L
    }

    fun observe(image: Image, nowMs: Long): Scene {
        if (image.planes.isEmpty() || image.planes[0].pixelStride < 3) {
            return Scene("ZONE_UI_WAIT", false, false, false, false, 0, 0)
        }
        val plane = image.planes[0]
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val limit = buffer.limit()

        fun rgb(nx: Float, ny: Float): Int {
            val x = (nx * width).toInt().coerceIn(0, width - 1)
            val y = (ny * height).toInt().coerceIn(0, height - 1)
            val offset = y * rowStride + x * pixelStride
            if (offset + 2 >= limit) return 0
            return ((buffer.get(offset).toInt() and 255) shl 16) or
                ((buffer.get(offset + 1).toInt() and 255) shl 8) or
                (buffer.get(offset + 2).toInt() and 255)
        }

        // Sample a coarse 3x3 grid where the Com2uS pitch-direction/strike-zone
        // graphic appears. Saturated red/blue cells are distinct from our cyan/yellow HUD.
        var coloredCells = 0
        var coloredSamples = 0
        for (cellY in 0 until 3) for (cellX in 0 until 3) {
            var colored = 0
            var sampled = 0
            for (sy in 0 until 5) for (sx in 0 until 5) {
                val nx = 0.405f + (cellX + (sx + 0.5f) / 5f) * 0.19f / 3f
                val ny = 0.285f + (cellY + (sy + 0.5f) / 5f) * 0.42f / 3f
                val c = rgb(nx, ny)
                val r = c shr 16
                val g = (c shr 8) and 255
                val b = c and 255
                if ((r > g + 28 && r > b + 22 && r > 80) ||
                    (b > r + 25 && b > g + 10 && b > 80)) colored++
                sampled++
            }
            if (colored >= 5) coloredCells++
            coloredSamples += colored
        }
        val zoneCue = coloredCells >= 2 && coloredSamples >= 16

        var changed = 0
        for (y in 0 until 8) for (x in 0 until 12) {
            val c = rgb(0.08f + x * 0.84f / 12f, 0.15f + y * 0.72f / 8f)
            val luma = ((c shr 16) + ((c shr 8) and 255) + (c and 255)) / 3
            val index = y * 12 + x
            if (initialized && abs(luma - prior[index]) > 45) changed++
            prior[index] = luma
        }
        val cut = initialized && changed >= 42
        initialized = true
        var pitchWindowStarted = false
        if (cut) {
            // The pitch often starts with a large screen change at the same instant
            // the colored aiming UI disappears. Preserve that edge as the pitch cue.
            val uiJustFaded = !zoneCue && zoneSeen && previousZoneVisible
            if (uiJustFaded) {
                previousZoneVisible = false
                pitchWindowUntilMs = nowMs + pitchWindowDurationMs
                pitchWindowStarted = true
            } else {
                zoneSeen = false
                previousZoneVisible = false
                visibleFrames = 0
                pitchWindowUntilMs = 0L
            }
            val active = pitchWindowUntilMs > 0L && nowMs <= pitchWindowUntilMs
            return Scene(if (active) "PITCH_WINDOW" else "SCENE_CUT", true, false,
                pitchWindowStarted, active, coloredCells, changed)
        }

        if (zoneCue) {
            visibleFrames = (visibleFrames + 1).coerceAtMost(3)
            if (visibleFrames >= 2) {
                zoneSeen = true
                previousZoneVisible = true
                pitchWindowUntilMs = 0L
            }
        } else {
            visibleFrames = 0
            if (zoneSeen && previousZoneVisible) {
                previousZoneVisible = false
                pitchWindowUntilMs = nowMs + pitchWindowDurationMs
                pitchWindowStarted = true
            }
        }

        val pitchWindowActive = pitchWindowUntilMs > 0L && nowMs <= pitchWindowUntilMs
        val state = when {
            visibleFrames >= 2 -> "ZONE_UI_VISIBLE"
            pitchWindowActive -> "PITCH_WINDOW"
            zoneSeen -> "POST_PITCH_WAIT"
            else -> "ZONE_UI_WAIT"
        }
        return Scene(state, false, visibleFrames >= 2, pitchWindowStarted, pitchWindowActive, coloredCells, changed)
    }
}
