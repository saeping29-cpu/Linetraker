package com.example.linetracker

import android.content.Context
import android.graphics.*
import android.view.View

class BallOverlayHudView(context: Context) : View(context) {

    var showRoiGuide = true
    var roiRatio = RectF(0.42f, 0.24f, 0.58f, 0.75f)
    var strikeZoneRatio = RectF(0.4505f, 0.4105f, 0.5508f, 0.6312f)
    var swingTriggerYRatio = 0.50f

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

    private val ballFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val ballRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val trajectoryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 2f, 2f, Color.BLACK)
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
            val zoneLeft = w * strikeZoneRatio.left
            val zoneRight = w * strikeZoneRatio.right
            val zoneTop = h * strikeZoneRatio.top
            val zoneBottom = h * strikeZoneRatio.bottom
            canvas.drawRect(zoneLeft, zoneTop, zoneRight, zoneBottom, szPaint)
            val swingY = h * (strikeZoneRatio.top + strikeZoneRatio.height() * swingTriggerYRatio)
            canvas.drawLine(zoneLeft, swingY, zoneRight, swingY, swingLinePaint)
        }

        currentDetection?.let { ball ->
            val baseColor = if (!ball.isTrackConfirmed) Color.rgb(255, 193, 7) else if (ball.isPredicted) Color.YELLOW else if (ball.isStrikePredicted) {
                Color.rgb(0, 230, 118) // STRIKE: 초록색
            } else {
                Color.rgb(255, 23, 68)  // BALL: 빨간색
            }

            // Current-frame analysis has no predicted or projected coordinates.
            if (!ball.isCurrentFrameCandidate) {
                trajectoryPaint.color = Color.argb(180, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
                canvas.drawLine(ball.displayX, ball.displayY, ball.predictedImpactX, ball.predictedImpactY, trajectoryPaint)
            }

            // 공 위에 반투명 색상 채우기
            ballFillPaint.color = Color.argb(175, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            if (!ball.isPredicted) canvas.drawCircle(ball.displayX, ball.displayY, ball.radius + 4f, ballFillPaint)

            // 공 바깥쪽 링
            ballRingPaint.color = baseColor
            canvas.drawCircle(ball.displayX, ball.displayY, ball.radius + 12f, ballRingPaint)

            // 상태 텍스트
            val tag = if (ball.isPredicted) "위치 예측" else if (ball.isTrackConfirmed && ball.isStrikePredicted) "공 추적·존 통과" else if (ball.isTrackConfirmed) "공 추적" else "공 후보"
            labelPaint.color = baseColor
            val textWidth = labelPaint.measureText(tag)
            val padding = 18f
            val rightX = ball.displayX + ball.radius + padding
            val leftX = ball.displayX - ball.radius - padding - textWidth
            val preferredX = if (rightX + textWidth > w - 8f) leftX else rightX
            val textX = preferredX.coerceIn(8f, maxOf(8f, w - 8f - textWidth))
            val minY = minOf(labelPaint.textSize + 8f, maxOf(0f, h - 8f))
            val textY = (ball.displayY + 10f).coerceIn(minY, maxOf(minY, h - 8f))
            canvas.drawText(tag, textX, textY, labelPaint)
        }
    }
}
