package com.example.linetracker

import android.content.Context
import android.graphics.*
import android.view.View

class BallOverlayHudView(context: Context) : View(context) {

    var showRoiGuide = true
    var roiRatio = RectF(0.36f, 0.05f, 0.64f, 0.82f)
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)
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
            // 스트라이크 존 표시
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
            val baseColor = if (ball.isCurrentFrameCandidate) Color.rgb(255, 193, 7) else if (ball.isPredicted) Color.YELLOW else if (ball.isStrikePredicted) {
                Color.rgb(0, 230, 118) // STRIKE: 초록색
            } else {
                Color.rgb(255, 23, 68)  // BALL: 빨간색
            }

            // Current-frame analysis has no predicted or projected coordinates.
            if (!ball.isCurrentFrameCandidate) {
                trajectoryPaint.color = Color.argb(180, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
                canvas.drawLine(ball.x, ball.y, ball.predictedImpactX, ball.predictedImpactY, trajectoryPaint)
            }

            // 공 위에 반투명 색상 채우기
            ballFillPaint.color = Color.argb(175, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
            if (!ball.isPredicted) canvas.drawCircle(ball.x, ball.y, ball.radius + 4f, ballFillPaint)

            // 공 바깥쪽 링
            ballRingPaint.color = baseColor
            canvas.drawCircle(ball.x, ball.y, ball.radius + 12f, ballRingPaint)

            // 상태 텍스트
            val tag = if (ball.isCurrentFrameCandidate) "현재 프레임 후보" else if (ball.isPredicted) "위치 예측" else if (ball.isStrikePredicted) "스트라이크" else "볼"
            labelPaint.color = baseColor
            val textWidth = labelPaint.measureText(tag)
            val rightX = ball.x + ball.radius + 18f
            val leftX = ball.x - ball.radius - 18f - textWidth
            val textX = if (rightX + textWidth > w - 8f) leftX.coerceAtLeast(8f) else rightX.coerceAtLeast(8f)
            val textY = (ball.y + 10f).coerceIn(labelPaint.textSize + 8f, h - 8f)
            canvas.drawText(tag, textX, textY, labelPaint)
        }
    }
}
