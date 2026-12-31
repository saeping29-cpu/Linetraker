package com.example.linetracker

import android.content.Context
import android.graphics.*
import android.view.View

class BallOverlayHudView(context: Context) : View(context) {

    var showRoiGuide = true
    var roiRatio = DetectionRegion.bounds()
    val defaultStrikeZone = RectF(0.45f, 0.41f, 0.55f, 0.63f)
    var strikeZoneRatio = RectF(defaultStrikeZone)
    var zoneCalibrated = false
    var swingTriggerYRatio = 0.60f

    private var currentDetection: BallDetectionResult? = null

    private val roiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.CYAN
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(15f, 10f), 0f)
    }

    private val szPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(160, 255, 235, 59)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val swingLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(8f, 8f), 0f)
    }

    private val ballRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    fun updateDetection(result: BallDetectionResult?) {
        currentDetection = result
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        if (showRoiGuide) {
            // ROI 영역 표시
            canvas.drawRect(
                w * roiRatio.left, h * roiRatio.top,
                w * roiRatio.right, h * roiRatio.bottom,
                roiPaint
            )
            // A gray guide is only a placeholder until the game outline is confirmed.
            szPaint.color = if (zoneCalibrated) Color.argb(160, 255, 235, 59)
                else Color.argb(150, 180, 180, 180)
            canvas.drawRect(
                w * strikeZoneRatio.left, h * strikeZoneRatio.top,
                w * strikeZoneRatio.right, h * strikeZoneRatio.bottom,
                szPaint
            )
            // 스윙 임계 Y선 표시
            val swingY = h * swingTriggerYRatio
            canvas.drawLine(w * strikeZoneRatio.left - 30f, swingY, w * strikeZoneRatio.right + 30f, swingY, swingLinePaint)
        }

        currentDetection?.let { ball ->
            if (ball.isPredicted || !ball.x.isFinite() || !ball.y.isFinite() ||
                !ball.radius.isFinite() || ball.radius <= 0f) return@let
            // Draw the ring outside the observed ball. Keep its image visible.
            val guessCall = ball.guess?.takeIf {
                it.valid(android.os.SystemClock.elapsedRealtime()) && it.matches(ball.forecast)
            }?.call
            ballRingPaint.color = if (guessCall != null)
                DetectionDisplay.forecastColor(guessCall)
            else if (ball.observations.isNotEmpty())
                DetectionDisplay.forecastColor(ball.forecast?.call)
            else DetectionDisplay.color(ball.isStrikePredicted)
            canvas.drawCircle(ball.x, ball.y, ball.radius + ballRingPaint.strokeWidth / 2f + 1f, ballRingPaint)
        }
    }
}

