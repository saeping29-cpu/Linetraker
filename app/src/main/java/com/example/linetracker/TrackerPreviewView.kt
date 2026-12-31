package com.example.linetracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Read-only preview. Coordinates are in the original screen coordinate system. */
class TrackerPreviewView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var bitmap: Bitmap? = null
    private var detection: BallDetectionResult? = null
    private var region = RectF()

    fun update(image: Bitmap, bounds: RectF, result: BallDetectionResult?) {
        bitmap = image
        region = RectF(bounds)
        detection = result
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        canvas.drawColor(Color.rgb(22, 26, 32))
        paint.color = Color.WHITE
        paint.textSize = 13f * density
        val result = detection
        val status = when {
            result == null -> "공 탐색 중"
            result.forecast?.call == PitchForecastModel.Call.STRIKE -> "예상 스트라이크"
            result.forecast?.call == PitchForecastModel.Call.BALL -> "예상 볼"
            result.observations.isNotEmpty() -> "판정 대기"
            result.isStrikePredicted -> "스트라이크"
            else -> "볼"
        }
        canvas.drawText(status, 8f * density, 19f * density, paint)
        val image = bitmap ?: return
        val area = RectF(6f * density, 26f * density, width - 6f * density, height - 6f * density)
        if (area.width() <= 0 || area.height() <= 0) return
        val scale = minOf(area.width() / image.width, area.height() / image.height)
        val iw = image.width * scale
        val ih = image.height * scale
        val dest = RectF(area.centerX() - iw / 2, area.centerY() - ih / 2,
            area.centerX() + iw / 2, area.centerY() + ih / 2)
        paint.color = Color.WHITE
        canvas.drawBitmap(image, null, dest, paint)
        if (result != null && !result.isPredicted && region.width() > 0 && region.height() > 0) {
            val x = dest.left + (result.x - region.left) / region.width() * dest.width()
            val y = dest.top + (result.y - region.top) / region.height() * dest.height()
            paint.color = if (result.observations.isNotEmpty()) DetectionDisplay.forecastColor(result.forecast?.call)
                else DetectionDisplay.color(result.isStrikePredicted)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            canvas.drawCircle(x, y, maxOf(5f * density, result.radius / region.width() * dest.width()), paint)
            paint.style = Paint.Style.FILL
        }
    }
}
