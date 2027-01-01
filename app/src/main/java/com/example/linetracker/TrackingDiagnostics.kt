package com.example.linetracker

import android.graphics.Rect
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File

/** One JSON object per submitted video frame, in the same time base as the encoder. */
class TrackingDiagnostics(private val file: File, private val region: Rect) {
    private var writer: BufferedWriter? = file.bufferedWriter()
    private var firstNs = -1L
    private var count = 0

    fun write(timeNs: Long, result: BallDetectionResult?, candidates: Int, scene: Boolean) {
        val out = writer ?: return
        if (firstNs < 0) firstNs = timeNs
        try {
            val row = JSONObject().apply {
                put("t_ms", (timeNs - firstNs) / 1_000_000.0)
                put("t_elapsed_ms", timeNs / 1_000_000L)
                put("roi_left", region.left); put("roi_top", region.top)
                put("roi_width", region.width()); put("roi_height", region.height())
                put("candidates", candidates); put("scene_change", scene)
                put("x", if (result == null) JSONObject.NULL else (result.x - region.left) / region.width().toDouble())
                put("y", if (result == null) JSONObject.NULL else (result.y - region.top) / region.height().toDouble())
                put("predicted", result?.isPredicted ?: false)
                result?.let {
                    put("release_id",it.releaseTrackId);put("release_tracked",it.releaseTracked)
                    put("confidence",it.confidence)
                    it.observations.lastOrNull()?.let { sample ->
                        put("capture_elapsed_ms",sample.timeMs)
                        put("capture_to_record_ms",timeNs/1_000_000L-sample.timeMs)
                    }
                }
                result?.streak?.let { shape ->
                    put("streak_length_roi_px", shape.length)
                    put("streak_width_roi_px", shape.width)
                    if (shape.diameter.isFinite()) put("ball_diameter_roi_px", shape.diameter)
                    put("streak_axis_x", shape.axisX)
                    put("streak_axis_y", shape.axisY)
                }
                result?.forecast?.let { f ->
                    put("forecast", f.call.name)
                    put("forecast_x", (result.predictedImpactX - region.left) / region.width().toDouble())
                    put("forecast_y", (result.predictedImpactY - region.top) / region.height().toDouble())
                    put("forecast_eta_ms", f.etaMs)
                    put("forecast_pitch_id",f.pitchId);put("forecast_samples",f.samples)
                    put("forecast_velocity_y",f.velocityY);put("forecast_acceleration_y",f.accelerationY)
                    put("forecast_residual",f.residual)
                    put("forecast_crossing_elapsed_ms", f.crossingMs)
                    put("forecast_observed_elapsed_ms", f.observedAtMs)
                    put("forecast_x_uncertainty_roi_px", f.xUncertainty)
                    put("forecast_observed_crossing", f.crossed)
                }
            }
            out.write(row.toString())
            out.newLine()
            if (++count % 40 == 0) out.flush()
        } catch (e: Exception) {
            android.util.Log.w("TrackingDiagnostics", "진단 기록 실패", e)
            close()
        }
    }

    fun close() {
        try { writer?.close() } catch (_: Exception) {}
        writer = null
    }
}
