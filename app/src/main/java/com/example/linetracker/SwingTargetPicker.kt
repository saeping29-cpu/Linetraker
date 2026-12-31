package com.example.linetracker

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.os.Handler
import android.os.Looper

/** Touch is consumed by this overlay while choosing the game's button. */
class SwingTargetPicker(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())
    private var view: FrameLayout? = null
    private val timeout = Runnable { close() }
    fun close() {
        main.removeCallbacks(timeout)
        view?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        view = null
    }
    fun show(packageName: String, chosen: (Float, Float) -> Unit) =
        showPrompt("게임의 타격 버튼을 한 번 누르세요\n대상 앱  $packageName", chosen)

    fun showPrompt(prompt: String, chosen: (Float, Float) -> Unit) {
        close()
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.argb(35, 0, 0, 0))
            isClickable = true
        }
        val label = TextView(context).apply {
            text = prompt
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.argb(220, 25, 30, 36))
            setPadding(20, 12, 20, 12)
        }
        root.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        val cancel = Button(context).apply { text = "취소"; setOnClickListener { close() } }
        root.addView(cancel, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
        root.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_UP) {
                val metrics = context.resources.displayMetrics
                val x = (e.rawX / metrics.widthPixels).coerceIn(0f, 1f)
                val y = (e.rawY / metrics.heightPixels).coerceIn(0f, 1f)
                close()
                chosen(x, y)
            }
            true
        }
        val params = WindowManager.LayoutParams(-1, -1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        try { wm.addView(root, params); view = root; main.postDelayed(timeout, 15000) }
        catch (_: Exception) { view = null }
    }
}
