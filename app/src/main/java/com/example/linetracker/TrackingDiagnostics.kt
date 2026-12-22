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

    fun write(timeNs: Long, result: BallDetectionResult?, candidates: Int, scene: Boolean, aiCandidates: Int, pitchId: Long, pitchState: String, confidence: Float, modelReady: Boolean) {
        val out = writer ?: return
        if (firstNs < 0) firstNs = timeNs
        try {
            val row = JSONObject().apply {
                put("t_ms", (timeNs - firstNs) / 1_000_000.0)
                put("roi_left", region.left); put("roi_top", region.top)
                put("roi_width", region.width()); put("roi_height", region.height())
                put("candidates", candidates); put("scene_change", scene)
                put("x", if (result == null) JSONObject.NULL else (result.x - region.left) / region.width().toDouble())
                put("y", if (result == null) JSONObject.NULL else (result.y - region.top) / region.height().toDouble())
                put("ai_candidates", aiCandidates); put("pitch_id", pitchId); put("pitch_state", pitchState)
                put("ai_confidence", confidence.toDouble()); put("model_ready", modelReady)
                put("predicted", result?.isPredicted ?: false)
                put("strike_predicted", result?.isStrikePredicted ?: false)
                put("swing_trigger", result?.shouldTriggerSwing ?: false)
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
