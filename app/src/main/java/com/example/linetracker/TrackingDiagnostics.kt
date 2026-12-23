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

    fun write(timeNs: Long, result: BallDetectionResult?, analysis: CandidateStageReport, scene: Boolean) {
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
                put("rejected_large_uniform_or_ui", analysis.rejectedLarge)
                put("rejected_elongated_uniform_or_ui", analysis.rejectedElongated)
                put("rejected_shape", analysis.rejectedShape)
                put("rejected_low_contrast", analysis.rejectedContrast)
                put("continuity_rejected", analysis.continuityRejected)
                put("distance_from_track_px", analysis.distanceFromTrackPx ?: JSONObject.NULL)
                put("continuity_gate_px", analysis.continuityGatePx ?: JSONObject.NULL)
                put("scene_change", scene)
                put("x", if (result == null) JSONObject.NULL else (result.x - region.left) / region.width().toDouble())
                put("y", if (result == null) JSONObject.NULL else (result.y - region.top) / region.height().toDouble())
                put("predicted", false)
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
