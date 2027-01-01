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
    private var displayRadius = 0f
    private var lastRadiusAt = 0L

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
        strokeWidth = 1.5f
    }

    fun updateDetection(result: BallDetectionResult?) {
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = currentDetection
        displayRadius = if (result == null || previous == null || now-lastRadiusAt > 70 ||
            kotlin.math.hypot((result.x-previous.x).toDouble(), (result.y-previous.y).toDouble()) > 20)
            result?.radius ?: 0f
        else 0.7f*result.radius + 0.3f*displayRadius
        lastRadiusAt = now
        currentDetection = result
        postInvalidateOnAnimation()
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
            // Place the stroke inside the estimated boundary.
            val guessCall = ball.guess?.takeIf {
                it.valid(android.os.SystemClock.elapsedRealtime()) && it.matches(ball.forecast)
            }?.call
            ballRingPaint.color = if (guessCall != null)
                DetectionDisplay.forecastColor(guessCall)
            else if (ball.observations.isNotEmpty())
                DetectionDisplay.forecastColor(ball.forecast?.call)
            else DetectionDisplay.color(ball.isStrikePredicted)
            canvas.drawCircle(ball.x, ball.y, (displayRadius - ballRingPaint.strokeWidth / 2f).coerceAtLeast(1f), ballRingPaint)
        }
    }
}

