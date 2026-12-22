package com.example.linetracker

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.floor

/**
 * Small, trained RGB patch neural network: 12x12x3 -> 24 ReLU -> sigmoid.
 * The weights are packaged in the APK; no network or native ML runtime is needed.
 * Only the vision thread calls score(). Failure to load is fail-closed.
 */
internal class BallPatchClassifier(context: Context) {
    companion object {
        private const val SIDE = 12
        private const val INPUT = SIDE * SIDE * 3
        private const val HIDDEN = 24
        private const val FLOATS = INPUT * HIDDEN + HIDDEN + HIDDEN + 1
    }
    private val weights: FloatArray? = try {
        val bytes = context.assets.open("ball_patch_v1.bin").use { it.readBytes() }
        require(bytes.size == FLOATS * 4)
        val values = FloatArray(FLOATS)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values)
        require(values.all { it.isFinite() })
        values
    } catch (e: Exception) {
        Log.e("BallPatchClassifier", "공 분류 모델을 읽지 못함", e)
        null
    }
    val ready: Boolean get() = weights != null
    private val input = FloatArray(INPUT)
    private val hidden = FloatArray(HIDDEN)

    fun score(rgba: ByteArray, width: Int, height: Int, x: Float, y: Float, radius: Float): Float {
        val w = weights ?: return 0f
        val r = radius.coerceAtLeast(2f)
        var idx = 0
        for (iy in 0 until SIDE) {
            val sy = (y + ((iy + 0.5f) / SIDE * 3f - 1.5f) * r).coerceIn(0f, (height - 1).toFloat())
            val y0 = floor(sy).toInt()
            val y1 = (y0 + 1).coerceAtMost(height - 1)
            val fy = sy - y0
            for (ix in 0 until SIDE) {
                val sx = (x + ((ix + 0.5f) / SIDE * 3f - 1.5f) * r).coerceIn(0f, (width - 1).toFloat())
                val x0 = floor(sx).toInt()
                val x1 = (x0 + 1).coerceAtMost(width - 1)
                val fx = sx - x0
                val a = (y0 * width + x0) * 4
                val b = (y0 * width + x1) * 4
                val c = (y1 * width + x0) * 4
                val d = (y1 * width + x1) * 4
                for (ch in 0..2) {
                    val top = (rgba[a + ch].toInt() and 255) * (1f - fx) + (rgba[b + ch].toInt() and 255) * fx
                    val bot = (rgba[c + ch].toInt() and 255) * (1f - fx) + (rgba[d + ch].toInt() and 255) * fx
                    input[idx++] = (top * (1f - fy) + bot * fy) / 255f
                }
            }
        }
        // Hidden-major layout makes inner dot products contiguous.
        val biasOffset = INPUT * HIDDEN
        for (h in 0 until HIDDEN) {
            var sum = w[biasOffset + h]
            val offset = h * INPUT
            for (i in 0 until INPUT) sum += input[i] * w[offset + i]
            hidden[h] = sum.coerceAtLeast(0f)
        }
        var logit = w.last()
        for (h in 0 until HIDDEN) logit += hidden[h] * w[biasOffset + HIDDEN + h]
        return (1.0 / (1.0 + exp(-logit.toDouble().coerceIn(-40.0, 40.0)))).toFloat()
    }
}
