package com.example.linetracker

import android.graphics.RectF
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.pow

data class BallDetectionResult(
    val x: Float,
    val y: Float,
    val radius: Float,
    val isStrikePredicted: Boolean,
    val predictedImpactX: Float,
    val predictedImpactY: Float,
    val shouldTriggerSwing: Boolean
)

class BallTrackerEngine(
    private val screenWidth: Int,
    private val screenHeight: Int
) {
    // 1. 탐색 영역(ROI) 비율: 투수 릴리스 포인트 ~ 홈플레이트 상단
    var roiRatio = RectF(0.41f, 0.30f, 0.59f, 0.75f)

    // 2. 게임 화면 내 흰색 스트라이크 존 비율
    var strikeZoneRatio = RectF(0.45f, 0.41f, 0.55f, 0.63f)

    // 3. 스윙 발동 기준 Y좌표 비율 및 터치 지연 보정(ms)
    var swingTriggerYRatio = 0.60f
    var latencyOffsetMs = 70L

    private var prevGrayMat: Mat? = null
    private val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(3.0, 3.0))

    private data class TrackPoint(val t: Long, val x: Float, val y: Float, val r: Float)
    private val trajectory = ArrayDeque<TrackPoint>(12)

    // HSV 흰색 필터 범위
    private val lowerWhite = Scalar(0.0, 0.0, 200.0)
    private val upperWhite = Scalar(180.0, 55.0, 255.0)

    fun processFrame(rgbaFrame: Mat, timestampMs: Long): BallDetectionResult? {
        val roiLeft = (screenWidth * roiRatio.left).toInt().coerceIn(0, screenWidth - 1)
        val roiTop = (screenHeight * roiRatio.top).toInt().coerceIn(0, screenHeight - 1)
        val roiWidth = (screenWidth * roiRatio.width()).toInt().coerceIn(1, screenWidth - roiLeft)
        val roiHeight = (screenHeight * roiRatio.height()).toInt().coerceIn(1, screenHeight - roiTop)

        val roiRect = Rect(roiLeft, roiTop, roiWidth, roiHeight)
        val roiMat = Mat(rgbaFrame, roiRect)

        // 1) 그레이스케일 변환 및 프레임 차분 (움직이는 물체만 추출)
        val currGray = Mat()
        Imgproc.cvtColor(roiMat, currGray, Imgproc.COLOR_RGBA2GRAY)
        Imgproc.GaussianBlur(currGray, currGray, Size(5.0, 5.0), 0.0)

        if (prevGrayMat == null || prevGrayMat!!.size() != currGray.size()) {
            prevGrayMat?.release()
            prevGrayMat = currGray.clone()
            roiMat.release()
            currGray.release()
            return null
        }
        val diffMask = Mat()
        Core.absdiff(currGray, prevGrayMat, diffMask)
        Imgproc.threshold(diffMask, diffMask, 25.0, 255.0, Imgproc.THRESH_BINARY)

        currGray.copyTo(prevGrayMat)

        // 2) HSV 색상 필터링 (밝은 흰색 영역 추출)
        val bgrMat = Mat()
        val hsvMat = Mat()
        val whiteMask = Mat()
        Imgproc.cvtColor(roiMat, bgrMat, Imgproc.COLOR_RGBA2BGR)
        Imgproc.cvtColor(bgrMat, hsvMat, Imgproc.COLOR_BGR2HSV)
        Core.inRange(hsvMat, lowerWhite, upperWhite, whiteMask)

        // 3) 움직임 마스크 AND 흰색 마스크 결합 + 모폴로지 노이즈 제거
        val combinedMask = Mat()
        Core.bitwise_and(diffMask, whiteMask, combinedMask)
        Imgproc.morphologyEx(combinedMask, combinedMask, Imgproc.MORPH_OPEN, kernel)

        // 4) 윤곽선(Contour) 검출 및 원형도·크기 필터링
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(combinedMask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

        var bestBall: TrackPoint? = null
        var bestScore = 0.0

        for (contour in contours) {
            val area = Imgproc.contourArea(contour)
            if (area < 18.0 || area > 900.0) continue

            val contour2f = MatOfPoint2f(*contour.toArray())
            val peri = Imgproc.arcLength(contour2f, true)
            if (peri == 0.0) {
                contour2f.release()
                continue
            }

            val circularity = (4.0 * PI * area) / peri.pow(2)
            if (circularity < 0.65) {
                contour2f.release()
                continue
            }

            val center = Point()
            val radiusArr = FloatArray(1)
            Imgproc.minEnclosingCircle(contour2f, center, radiusArr)
            contour2f.release()

            val globalX = (roiLeft + center.x).toFloat()
            val globalY = (roiTop + center.y).toFloat()

            // 위에서 아래로 떨어지는 궤적 조건 검증
            val lastPoint = trajectory.peekLast()
            if (lastPoint != null && (timestampMs - lastPoint.t) < 250L) {
                val dy = globalY - lastPoint.y
                if (dy < -5f || dy > 160f) continue
            }

            if (circularity > bestScore) {
                bestScore = circularity
                bestBall = TrackPoint(timestampMs, globalX, globalY, radiusArr[0])
            }
        }

        roiMat.release(); currGray.release(); diffMask.release()
        bgrMat.release(); hsvMat.release(); whiteMask.release()
        combinedMask.release(); hierarchy.release()
        contours.forEach { it.release() }

        val detected = bestBall ?: run {
            if (trajectory.isNotEmpty() && timestampMs - trajectory.last.t > 300L) {
                trajectory.clear()
            }
            return null
        }

        trajectory.addLast(detected)
        if (trajectory.size > 10) trajectory.removeFirst()

        return evaluateTrajectoryAndColor(detected)
    }

    private fun evaluateTrajectoryAndColor(current: TrackPoint): BallDetectionResult {
        val szLeft = screenWidth * strikeZoneRatio.left
        val szRight = screenWidth * strikeZoneRatio.right
        val szBottom = screenHeight * strikeZoneRatio.bottom
        val targetSwingY = screenHeight * swingTriggerYRatio

        var predX = current.x
        val predY = targetSwingY
        var triggerSwing = false

        if (trajectory.size >= 2) {
            val first = trajectory.first
            val dt = (current.t - first.t).coerceAtLeast(1L).toFloat()
            val vx = (current.x - first.x) / dt
            val vy = (current.y - first.y) / dt

            if (vy > 0.1f) {
                val futureY = current.y + vy * latencyOffsetMs
                val timeToZone = ((targetSwingY - current.y) / vy).coerceAtLeast(0f)
                predX = current.x + vx * timeToZone

                if (current.y < targetSwingY && futureY >= targetSwingY) {
                    triggerSwing = true
                }
            }
        }

        val marginX = current.radius * 1.2f
        val isStrike = (predX in (szLeft - marginX)..(szRight + marginX)) &&
                       (current.y <= szBottom + current.radius * 2f)

        return BallDetectionResult(
            x = current.x,
            y = current.y,
            radius = current.radius,
            isStrikePredicted = isStrike,
            predictedImpactX = predX,
            predictedImpactY = predY,
            shouldTriggerSwing = triggerSwing
        )
    }

    fun close() {
        reset()
        kernel.release()
    }

    fun reset() {
        trajectory.clear()
        prevGrayMat?.release()
        prevGrayMat = null
    }
}
