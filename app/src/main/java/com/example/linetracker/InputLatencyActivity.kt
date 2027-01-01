package com.example.linetracker

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** Measure dispatch request -> actual DOWN/UP on our own view. Never tap the game. */
class InputLatencyActivity : AppCompatActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var status: TextView
    private lateinit var target: Button
    private lateinit var start: Button
    private var generation = 0
    private var round = 0
    private var active = false
    private var sent = -1L
    private var down = -1L
    private var up = -1L
    private var physicalDown = false
    private val downs = mutableListOf<Long>()
    private val ups = mutableListOf<Long>()
    private val callbacks = mutableListOf<Long>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 16, 24, 16)
        }
        status = TextView(this).apply {
            text = "접근성 입력 10회 측정 · 게임은 실행하지 않습니다.\n측정 중에는 화면을 직접 누르지 마세요."
            textSize = 18f
            gravity = Gravity.CENTER
        }
        target = Button(this).apply { text = "자동 입력 측정 대상" }
        target.setOnTouchListener { _, event ->
            if (active && sent >= 0 && event.actionMasked == MotionEvent.ACTION_DOWN) {
                down = SystemClock.elapsedRealtime() - sent
                physicalDown = true
            }
            if (active && sent >= 0 && physicalDown && event.actionMasked == MotionEvent.ACTION_UP) {
                up = SystemClock.elapsedRealtime() - sent
            }
            true
        }
        start = Button(this).apply {
            text = "10회 측정 시작"
            setOnClickListener {
                if (AutoSwingAccessibilityService.instance == null) {
                    status.text = "접근성 서비스를 먼저 활성화하세요."
                    return@setOnClickListener
                }
                generation++
                round = 0
                downs.clear(); ups.clear(); callbacks.clear()
                active = true; isEnabled = false
                main.postDelayed({ next(generation) }, 400L)
            }
        }
        root.addView(status)
        root.addView(target, LinearLayout.LayoutParams(400, 100))
        root.addView(start)
        setContentView(root)
    }
    private fun next(token: Int) {
        if (!active || token != generation) return
        if (!hasWindowFocus()) { finishTest("화면 포커스 상실"); return }
        if (round >= 10) { finishTest("측정 완료"); return }
        round++
        status.text = "입력 측정 $round / 10"
        val coords = IntArray(2)
        target.getLocationOnScreen(coords)
        down = -1L; up = -1L; physicalDown = false
        sent = SystemClock.elapsedRealtime()
        val current = round
        val result = AutoSwingAccessibilityService.instance?.performSwingTap(
            coords[0] + target.width / 2f, coords[1] + target.height / 2f, packageName
        ) { outcome, latency ->
            if (active && token == generation && current == round && sent >= 0) {
                if (outcome == "completed") {
                    callbacks.add(latency)
                    if (down >= 0) downs.add(down)
                    if (up >= 0) ups.add(up)
                }
                sent = -1
                main.postDelayed({ next(token) }, 350L)
            }
        }
        if (result?.accepted != true) {
            sent = -1
            if (result?.reason == "package_mismatch") { finishTest("접근성 대상 확인 실패"); return }
            main.postDelayed({ next(token) }, 350L)
        } else {
            main.postDelayed({
                if (active && token == generation && current == round && sent >= 0) {
                    sent = -1
                    main.postDelayed({ next(token) }, 350L)
                }
            }, 750L)
        }
    }
    private fun finishTest(label: String) {
        active = false; sent = -1; main.removeCallbacksAndMessages(null)
        start.isEnabled = true
        fun stats(values: List<Long>): String {
            if (values.isEmpty()) return "측정 없음"
            val s = values.sorted()
            return "${s[s.size / 2]}ms (범위 ${s.first()}–${s.last()}ms, ${s.size}회)"
        }
        status.text = "$label · 성공 ${downs.size}/10\n누르기: ${stats(downs)}\n떼기: ${stats(ups)}\n콜백: ${stats(callbacks)}\n게임 자체의 반응 지연은 별도입니다."
    }
    override fun onPause() {
        generation++
        if (active) finishTest("측정 중단")
        super.onPause()
    }
}
