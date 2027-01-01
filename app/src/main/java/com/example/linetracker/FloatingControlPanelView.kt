package com.example.linetracker

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.*

class FloatingControlPanelView(
    context: Context,
    private val windowManager: WindowManager,
    private val layoutParams: WindowManager.LayoutParams,
    private val onToggleTracking: (Boolean) -> Unit,
    private val onSwingYChanged: (Float) -> Unit,
    private val onLatencyChanged: (Long) -> Unit,
    private val onAutoSwingToggled: (Boolean) -> Unit,
    private val onChooseSwingTarget: () -> Unit,
    private val onTimingFeedback: (Int) -> Unit,
    private val initialTargetY: Float,
    private val initialLatency: Long,
    private val onRecordToggle: () -> Unit,
    private val onAdjustRegion: () -> Unit,
    private val onResultAction: (Int) -> Unit,
    private val onCloseRequested: () -> Unit
) : LinearLayout(context) {

    private val resultActions = LinearLayout(context).apply { orientation = VERTICAL }
    private val resultScroll = ScrollView(context).apply {
        visibility = GONE
        addView(resultActions)
    }
    private var isTracking = true
    private var isAutoSwingEnabled = false
    private val statusDot: TextView
    private val infoText: TextView
    private val zoneText: TextView
    private val recordButton: Button
    private val fpsText: TextView
    private val timingText: TextView
    private lateinit var autoSwingSwitch: Switch
    private lateinit var delaySeek: SeekBar

    init {
        orientation = VERTICAL
        setPadding(28, 22, 28, 22)
        background = GradientDrawable().apply {
            setColor(Color.argb(220, 24, 28, 34))
            cornerRadius = 24f
            setStroke(2, Color.argb(120, 100, 115, 135))
        }

        // 헤더 (드래그 이동 지원 + 닫기 버튼)
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = "야구공 추적기"
            setTextColor(Color.WHITE)
            textSize = 14f
            paint.isFakeBoldText = true
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.LTGRAY)
            textSize = 15f
            setPadding(16, 4, 4, 4)
            setOnClickListener { onCloseRequested() }
        }
        header.addView(title)
        header.addView(closeBtn)
        addView(header)

        // 상태 표시 및 시작/정지 버튼 줄
        val controlRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 14, 0, 14)
        }
        statusDot = TextView(context).apply {
            text = "● 추적 중"
            setTextColor(Color.rgb(0, 230, 118))
            textSize = 12f
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        val startBtn = Button(context).apply {
            text = "시작"
            textSize = 11f
            setBackgroundColor(Color.rgb(46, 125, 50))
            setTextColor(Color.WHITE)
            setOnClickListener {
                isTracking = true
                statusDot.text = "● 추적 중"
                statusDot.setTextColor(Color.rgb(0, 230, 118))
                onToggleTracking(true)
            }
        }
        val stopBtn = Button(context).apply {
            text = "정지"
            textSize = 11f
            setBackgroundColor(Color.rgb(66, 66, 66))
            setTextColor(Color.WHITE)
            setOnClickListener {
                isTracking = false
                statusDot.text = "● 일시정지"
                statusDot.setTextColor(Color.rgb(255, 171, 0))
                onToggleTracking(false)
            }
        }
        controlRow.addView(statusDot)
        controlRow.addView(startBtn)
        controlRow.addView(stopBtn)
        addView(controlRow)

        // 스윙 기준 높이 슬라이더 (50% ~ 70%)
        val swingLabel = TextView(context).apply {
            text = "타격 기준 높이: ${(initialTargetY * 100).toInt()}%"
            setTextColor(Color.LTGRAY)
            textSize = 12f
        }
        val swingSeek = SeekBar(context).apply {
            max = 12
            progress = ((initialTargetY * 100).toInt() - 50).coerceIn(0, 12)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val pct = 50 + p
                    swingLabel.text = "타격 기준 높이: $pct%"
                    onSwingYChanged(pct / 100f)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        addView(swingLabel)
        addView(swingSeek)

        // 터치 지연 슬라이더 (0ms ~ 150ms)
        val delayLabel = TextView(context).apply {
            text = "입력 지연 보정: ${initialLatency}ms"
            setTextColor(Color.LTGRAY)
            textSize = 12f
            setPadding(0, 10, 0, 0)
        }
        delaySeek = SeekBar(context).apply {
            max = 150
            progress = initialLatency.toInt().coerceIn(0, 150)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    delayLabel.text = "입력 지연 보정: ${p}ms"
                    if (fromUser) onLatencyChanged(p.toLong())
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        addView(delayLabel)
        addView(delaySeek)

        // 자동 스윙 토글
        autoSwingSwitch = Switch(context).apply {
            text = "자동 스윙 (스트라이크만)"
            setTextColor(Color.WHITE)
            textSize = 12f
            isChecked = false
            setPadding(0, 10, 0, 6)
            setOnCheckedChangeListener { _, checked ->
                isAutoSwingEnabled = checked
                onAutoSwingToggled(checked)
            }
        }
        addView(autoSwingSwitch)
        addView(Button(context).apply {
            text = "타격 버튼 위치 설정"
            textSize = 11f
            setOnClickListener { onChooseSwingTarget() }
        })
        timingText = TextView(context).apply {
            text = "자동 타격 꺼짐"
            setTextColor(Color.LTGRAY)
            textSize = 11f
        }
        addView(timingText)
        val feedbackRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        for ((label, value) in listOf("빠름" to -1, "맞음" to 0, "늦음" to 1)) {
            feedbackRow.addView(Button(context).apply {
                text = label
                textSize = 11f
                setOnClickListener { onTimingFeedback(value) }
            })
        }
        addView(feedbackRow)

        // 실시간 좌표/판정 로그
        zoneText = TextView(context).apply {
            text = "게임 존 찾는 중 · 자동 타격 대기"
            setTextColor(Color.LTGRAY)
            textSize = 11f
        }
        addView(zoneText)
        infoText = TextView(context).apply {
            text = "공: 대기 중\n궤적: -"
            setTextColor(Color.rgb(176, 190, 197))
            textSize = 11f
            setPadding(0, 8, 0, 0)
        }
        addView(infoText)
        addView(Button(context).apply {
            text = "탐지 범위 확인"
            textSize = 11f
            setOnClickListener { onAdjustRegion() }
        })
        fpsText = TextView(context).apply {
            text = "처리 속도: 측정 중"
            setTextColor(Color.LTGRAY)
        }
        addView(fpsText)
        recordButton = Button(context).apply {
            text = "녹화 시작"
            setOnClickListener { onRecordToggle() }
        }
        addView(recordButton)

        val resultButton = Button(context).apply {
            text = "자동 학습 데이터"
            setOnClickListener { resultScroll.visibility = if(resultScroll.visibility == VISIBLE) GONE else VISIBLE }
        }
        addView(resultButton)
        addView(resultScroll, LayoutParams(LayoutParams.MATCH_PARENT, (180 * resources.displayMetrics.density).toInt()))
        for ((label, action) in listOf("판정 영역 지정" to 0, "볼 결과 즉시 등록" to 1,
                "스트라이크 결과 즉시 등록" to 2, "학습 데이터 내보내기" to 3,
                "타격 타이밍 영역 지정" to 4, "빠름 화면 등록" to 5,
                "정확 화면 등록" to 6, "늦음 화면 등록" to 7, "타이밍 학습 초기화" to 8)) {
            resultActions.addView(Button(context).apply {
                text = label
                textSize = 11f
                setOnClickListener { onResultAction(action) }
            })
        }

        // 드래그로 패널 위치 이동
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    layoutParams.x = initialX + (event.rawX - initialTouchX).toInt()
                    layoutParams.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(this, layoutParams)
                    true
                }
                else -> false
            }
        }
    }

    fun setAutoSwingChecked(checked: Boolean) {
        if (::autoSwingSwitch.isInitialized && autoSwingSwitch.isChecked != checked)
            autoSwingSwitch.isChecked = checked
    }
    fun updateTimingStatus(message: String) { timingText.text = message }
    fun updateLatency(ms: Long) { if (::delaySeek.isInitialized) delaySeek.progress = ms.toInt().coerceIn(0, 150) }

    fun updateRecording(recording: Boolean) {
        post { recordButton.text = if (recording) "녹화 정지" else "녹화 시작" }
    }

    fun updateFps(fps: Int, analysisMs: Double, blurMs: Double, modelMs: Double, recordingMs: Double) {
        val details = java.util.Locale.US
        val line = String.format(details, "분석 %.1fms · 흐림 %.1fms · 후보 %.1fms",
            analysisMs, blurMs, modelMs)
        val recording = if (recordingMs >= 0.1)
            String.format(details, "\n녹화 처리 %.1fms", recordingMs) else ""
        post { fpsText.text = "처리 속도: ${fps} fps\n$line$recording" }
    }

    fun updateTelemetry(result: BallDetectionResult?, zone: android.graphics.RectF?, targetY: Float,
                        guess: GameGuessHitDetector.Reading?) {
        post {
            val zoneStatus = when {
                zone == null -> "게임 존 찾는 중 · 자동 타격 대기"
                targetY < zone.top || targetY > zone.bottom -> "게임 존 설정 완료 · 타격 기준선 존 밖"
                else -> "게임 존 자동 설정 완료"
            }
            if (zoneText.text.toString() != zoneStatus) zoneText.text = zoneStatus
            val guessText = when (guess?.call) {
                PitchForecastModel.Call.STRIKE -> "게스히팅 · 스트라이크"
                PitchForecastModel.Call.BALL -> "게스히팅 · 볼"
                else -> null
            }
            if (result == null) {
                infoText.text = "공: 탐색 중...\n" + (guessText ?: "궤적: -")
            } else {
                val forecast = result.forecast
                val verdict = when {
                    guessText != null -> guessText
                    result.isPredicted -> "위치 예측 중"
                    forecast?.crossed == true && forecast.call == PitchForecastModel.Call.STRIKE -> "스트라이크 통과"
                    forecast?.call == PitchForecastModel.Call.STRIKE -> "예상 스트라이크"
                    forecast?.call == PitchForecastModel.Call.BALL -> "예상 볼"
                    result.observations.isNotEmpty() -> "판정 대기"
                    result.isStrikePredicted -> "스트라이크 (존 안)"
                    else -> "볼 (존 밖)"
                }
                val detail = if (forecast == null) "" else {
                    val eta = if (forecast.crossed) "통과" else "${(forecast.crossingMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)}ms 후"
                    " · ${result.predictedImpactX.toInt()},${result.predictedImpactY.toInt()} · $eta"
                }
                val early = result.early?.let {
                    val pct = (it.strikeProbability * 100).toInt().coerceIn(0, 100)
                    val eta = (it.crossingMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0)
                    "\n${if (result.releaseTracked) "릴리스 추적" else "궤적 추적"} · 스트라이크 추정 ${pct}% · 도착 ${eta}ms 후"
                } ?: ""
                infoText.text = "공: x=${result.x.toInt()}, y=${result.y.toInt()} r=${DetectionDisplay.radiusText(result.radius)}px\n궤적: $verdict$detail$early"
            }
        }
    }
}


