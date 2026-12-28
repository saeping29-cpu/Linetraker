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

    fun write(
        timeNs: Long,
        result: BallDetectionResult?,
        analysis: CandidateStageReport,
        scene: Boolean,
        cameraState: String,
        pitchWindowActive: Boolean,
        zoneUiVisible: Boolean,
        zoneUiColoredCells: Int,
        sceneChangedSamples: Int
    ) {
        val out = writer ?: return
        if (firstNs < 0) firstNs = timeNs
        try {
            val row = JSONObject().apply {
                put("t_ms", (timeNs - firstNs) / 1_000_000.0)
                put("roi_left", region.left); put("roi_top", region.top)
                put("roi_width", region.width()); put("roi_height", region.height())
                put("candidates", analysis.survivorCount)
                put("analysis_status", if (scene) "SCENE_CHANGE" else analysis.status)
                put("bright_components", analysis.brightComponents)
                put("local_peak_components", analysis.localPeakComponents)
                put("rejected_small", analysis.rejectedSmall)
                put("rejected_boundary", analysis.rejectedBoundary)
                put("rejected_large_uniform_or_ui", analysis.rejectedLarge)
                put("rejected_elongated_uniform_or_ui", analysis.rejectedElongated)
                put("rejected_shape", analysis.rejectedShape)
                put("rejected_low_contrast", analysis.rejectedContrast)
                put("rejected_no_temporal_motion", analysis.rejectedNoMotion)
                put("continuity_rejected", analysis.continuityRejected)
                put("distance_from_track_px", analysis.distanceFromTrackPx ?: JSONObject.NULL)
                put("continuity_gate_px", analysis.continuityGatePx ?: JSONObject.NULL)
                put("track_vx_px_ms", analysis.velocityX ?: JSONObject.NULL)
                put("track_vy_px_ms", analysis.velocityY ?: JSONObject.NULL)
                put("track_ay_px_ms2", analysis.accelerationY ?: JSONObject.NULL)
                put("stall_frames", analysis.stallFrames)
                put("camera_state", cameraState)
                put("pitch_window_active", pitchWindowActive)
                put("zone_ui_visible", zoneUiVisible)
                put("zone_ui_colored_cells", zoneUiColoredCells)
                put("scene_changed_samples", sceneChangedSamples)
                put("scene_change", scene)
                val confirmed = result?.isTrackConfirmed == true
                put("x", if (!confirmed) JSONObject.NULL else (result!!.x - region.left) / region.width().toDouble())
                put("y", if (!confirmed) JSONObject.NULL else (result!!.y - region.top) / region.height().toDouble())
                put("candidate_x", if (result == null) JSONObject.NULL else (result.x - region.left) / region.width().toDouble())
                put("candidate_y", if (result == null) JSONObject.NULL else (result.y - region.top) / region.height().toDouble())
                put("strike_predicted", result?.isStrikePredicted ?: false)
                put("swing_triggered", result?.shouldTriggerSwing ?: false)
                put("swing_delay_ms", result?.swingDelayMs ?: JSONObject.NULL)
                put("impact_x", if (!confirmed) JSONObject.NULL else (result!!.predictedImpactX - region.left) / region.width().toDouble())
                put("impact_y", if (!confirmed) JSONObject.NULL else (result!!.predictedImpactY - region.top) / region.height().toDouble())
                put("predicted", false)
                put("track_confirmed", result?.isTrackConfirmed ?: false)
                put("candidates_detail", org.json.JSONArray().apply {
                    analysis.candidates.forEach { candidate ->
                        put(JSONObject().apply {
                            put("x", (candidate.x - region.left) / region.width().toDouble())
                            put("y", (candidate.y - region.top) / region.height().toDouble())
                            put("r", candidate.radius / region.width().toDouble())
                            put("source", candidate.source)
                            put("outcome", candidate.outcome)
                            put("reason", candidate.reason)
                            put("score", candidate.score)
                            put("motion_support", candidate.motionSupport)
                            put("selected", candidate.selected)
                        })
                    }
                })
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
