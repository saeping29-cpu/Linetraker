package com.example.linetracker

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.Gravity
import android.view.WindowManager
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import android.content.ContentValues
import android.provider.MediaStore
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class CaptureAndTrackService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private lateinit var windowManager: WindowManager
    private lateinit var hudView: BallOverlayHudView
    private lateinit var controlPanelView: FloatingControlPanelView
    private lateinit var trackerEngine: BallTrackerEngine

    private lateinit var visionThread: HandlerThread
    private lateinit var visionHandler: Handler

    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDensity = 0
    private var recorder: ScreenRecorder? = null
    private var recordingFile: File? = null
    private var diagnostics: TrackingDiagnostics? = null
    private var diagnosticFile: File? = null
    private var recordWidth = 0
    private var recordHeight = 0
    private var nextFrameNs = 0L
    private var fpsStart = 0L
    private var frameCount = 0
    private var analysisNs = 0L
    private var blurNs = 0L
    private var modelNs = 0L
    private var recordingNs = 0L
    private var lastUi = 0L
    private val pendingHud = AtomicBoolean(false)
    private data class HudFrame(val hit: BallDetectionResult?, val scene: Boolean, val zone: android.graphics.RectF?)
    private val latestHud = AtomicReference<HudFrame?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val renderHud = Runnable {
        val latest = latestHud.getAndSet(null)
        pendingHud.set(false)
        if (!closing && isTrackingActive && latest != null) {
            hudView.showRoiGuide = !latest.scene
            hudView.zoneCalibrated = latest.zone != null
            hudView.strikeZoneRatio = latest.zone ?: hudView.defaultStrikeZone
            hudView.updateDetection(latest.hit)
        }
    }
    @Volatile private var closing = false
    @Volatile private var isTrackingActive = true
    @Volatile private var isAutoSwingEnabled = false
    private lateinit var results: AutoResultCollector
    private lateinit var timingResults: TimingFeedbackCollector
    private lateinit var swing: SwingCoordinator
    private lateinit var picker: SwingTargetPicker
    private val timingPrefs by lazy { getSharedPreferences("swing_timing", MODE_PRIVATE) }
    private var targetY = 0.60f
    private val captureClock = FrameCaptureClock()
    private var rejectedFrame = false
    private var responseMs = 70L
    private data class SwingFrame(val time: Long, val hit: BallDetectionResult?, val blocked: Boolean,
        val guess: GameGuessHitDetector.Reading?)
    private val latestSwingFrame = AtomicReference<SwingFrame?>(null)
    private val swingPostPending = AtomicBoolean(false)
    private val deliverSwing = object : Runnable {
        override fun run() {
            val frame = latestSwingFrame.getAndSet(null)
            swingPostPending.set(false)
            if (!closing && frame != null && isAutoSwingEnabled) {
                swing.onFrame(frame.time, frame.hit, frame.blocked, frame.guess)
                if (!swing.isEnabled) disarmSwing()
            }
            if (!closing && latestSwingFrame.get() != null && swingPostPending.compareAndSet(false, true))
                mainHandler.post(this)
        }
    }

    override fun onCreate() {
        super.onCreate()
        OpenCVLoader.initLocal()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        visionThread = HandlerThread("BallVisionThread", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        visionHandler = Handler(visionThread.looper)
        results = AutoResultCollector(this)
        timingResults = TimingFeedbackCollector(this)

        trackerEngine = BallTrackerEngine(screenWidth, screenHeight, this, visionHandler)
        android.widget.Toast.makeText(this,
            if (trackerEngine.isForestActive) "타격 버튼 위치를 설정한 후 자동 타격을 켜세요" else "기존 탐지 모드 · 자동 타격 사용 불가",
            android.widget.Toast.LENGTH_LONG).show()


        targetY = timingPrefs.getFloat("target_y", 0.60f).coerceIn(0.50f, 0.62f)
        responseMs = timingPrefs.getLong("response_ms", 70L).coerceIn(0, 150)
        picker = SwingTargetPicker(this)
        swing = SwingCoordinator(this, screenWidth, screenHeight) { message ->
            if (::controlPanelView.isInitialized) controlPanelView.updateTimingStatus(message)
        }
        swing.configure(targetY, responseMs)
        trackerEngine.swingTriggerYRatio = targetY
        trackerEngine.latencyOffsetMs = responseMs
        setupOverlayHud()
        setupFloatingControlPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>("DATA") ?: return START_NOT_STICKY

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, data)

        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, Handler(Looper.getMainLooper()))
        startScreenCapture()
        return START_NOT_STICKY
    }

    private fun setupOverlayHud() {
        hudView = BallOverlayHudView(this)
        hudView.roiRatio = android.graphics.RectF(trackerEngine.roiRatio)
        hudView.swingTriggerYRatio = targetY
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Allow Android 12+ to pass touches through the non-touchable HUD.
            alpha = 0.5f
        }
        windowManager.addView(hudView, params)
    }

    private fun setupFloatingControlPanel() {
        val panelParams = WindowManager.LayoutParams(
            (screenWidth * 0.28f).toInt().coerceAtLeast(480),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth - (screenWidth * 0.28f).toInt().coerceAtLeast(480)).coerceAtLeast(0)
            y = 40
        }

        controlPanelView = FloatingControlPanelView(
            context = this,
            windowManager = windowManager,
            layoutParams = panelParams,
            onToggleTracking = { active ->
                if (!active) disarmSwing()
                isTrackingActive = false
                visionHandler.post { captureClock.reset(); rejectedFrame = false; trackerEngine.reset() }
                hudView.updateDetection(null)
                hudView.visibility = if (active) android.view.View.VISIBLE else android.view.View.GONE
                isTrackingActive = active
            },
            onSwingYChanged = { ratio ->
                swing.resetLearning()
                targetY = ratio.coerceIn(0.50f, 0.62f)
                timingPrefs.edit().putFloat("target_y", targetY).apply()
                swing.configure(targetY, responseMs)
                visionHandler.post { trackerEngine.swingTriggerYRatio = ratio }
                hudView.swingTriggerYRatio = ratio
                hudView.postInvalidate()
            },
            onLatencyChanged = { ms ->
                swing.resetLearning()
                responseMs = ms.coerceIn(0, 150)
                timingPrefs.edit().putLong("response_ms", responseMs).apply()
                swing.configure(targetY, responseMs)
                visionHandler.post { trackerEngine.latencyOffsetMs = ms }
            },
            onAutoSwingToggled = { enabled ->
                if (!enabled) {
                    isAutoSwingEnabled = false
                    if (swing.isEnabled) swing.setEnabled(false)
                } else {
                    isAutoSwingEnabled = isTrackingActive && trackerEngine.isForestActive && swing.setEnabled(true)
                    if (!isAutoSwingEnabled) {
                        if (!trackerEngine.isForestActive) controlPanelView.updateTimingStatus("가로 학습 모드에서만 사용 가능")
                        mainHandler.post { if (::controlPanelView.isInitialized) controlPanelView.setAutoSwingChecked(false) }
                    }
                }
            },
            onChooseSwingTarget = { chooseSwingTarget() },
            onTimingFeedback = { value ->
                if (!swing.feedback(value)) {
                    Toast.makeText(this, "최근 타격 후 한 번만 평가할 수 있습니다", Toast.LENGTH_SHORT).show()
                }
            },
            initialTargetY = targetY,
            initialLatency = responseMs,
            onRecordToggle = { visionHandler.post { toggleRecording() } },
            onAdjustRegion = {
                RegionCalibrationDialog.show(this)
            },
            onResultAction = { action -> resultAction(action) },
            onCloseRequested = {
                stopSelf()
            }
        )
        windowManager.addView(controlPanelView, panelParams)
    }

    private fun startScreenCapture() {
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "BallCaptureDisplay",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            visionHandler
        )

        imageReader?.setOnImageAvailableListener({ reader ->
            if (closing) return@setOnImageAvailableListener
            val image = try { reader.acquireLatestImage() }
            catch (e: Exception) {
                if (!closing) handleFrameError("acquire_image", e)
                null
            } ?: return@setOnImageAvailableListener
            try {
                if (closing || !isTrackingActive) return@setOnImageAvailableListener

                val now = SystemClock.elapsedRealtime()
                val capturedAt = captureClock.captureMs(image.timestamp, System.nanoTime(), now)
                if (capturedAt < 0 || now - capturedAt > PitchForecastModel.MAX_FRAME_AGE_MS) {
                    if (!rejectedFrame) {
                        rejectedFrame = true
                        if (isAutoSwingEnabled) {
                            latestSwingFrame.set(SwingFrame(now, null, false, null))
                            if (swingPostPending.compareAndSet(false, true)) mainHandler.post(deliverSwing)
                        }
                    }
                    return@setOnImageAvailableListener
                }
                rejectedFrame = false
                val plane = image.planes[0]
                val buffer = plane.buffer
                require(buffer.isDirect && FrameInputLayout.fits(screenWidth, screenHeight,
                    plane.pixelStride, plane.rowStride, buffer.remaining())) {
                    "Invalid RGBA frame: ${screenWidth}x${screenHeight}, pixelStride=${plane.pixelStride}, rowStride=${plane.rowStride}, bytes=${buffer.remaining()}"
                }
                val rgbaMat = Mat(screenHeight, screenWidth, CvType.CV_8UC4,
                    buffer.slice(), plane.rowStride.toLong())

                val result = try {
                    val analysisStart = SystemClock.elapsedRealtimeNanos()
                    val detection = trackerEngine.processFrame(rgbaMat, capturedAt)
                    analysisNs += SystemClock.elapsedRealtimeNanos() - analysisStart
                    blurNs += trackerEngine.lastBlurNs
                    modelNs += trackerEngine.lastModelNs
                    // Timing uses each processed frame before video encoding or overlay work.
                    if (!closing && isTrackingActive && isAutoSwingEnabled) {
                        val blocked = trackerEngine.trajectoryBlocked || trackerEngine.detectedStrikeZone == null
                        val guess = trackerEngine.guessReading(capturedAt)
                        val timingHit = trackerEngine.swingDetection
                        // Preserve unconsumed observations over a miss. A scene
                        // cut must reach the main thread before later frames.
                        latestSwingFrame.updateAndGet { previous ->
                            val recentObservation = previous != null && previous.hit != null &&
                                capturedAt >= previous.time && capturedAt - previous.time <= PitchForecastModel.MAX_FRAME_AGE_MS
                            when {
                                previous?.blocked == true -> previous
                                timingHit == null && !blocked && recentObservation ->
                                    previous!!.copy(guess = guess)
                                else -> SwingFrame(capturedAt, timingHit, blocked, guess)
                            }
                        }
                        if (swingPostPending.compareAndSet(false, true)) mainHandler.post(deliverSwing)
                    }
                    results.frame(rgbaMat, capturedAt, detection)
                    // Submit timing work before optional template recognition and recording.
                    val ticket=swing.feedbackTicket
                    val timingLabel=timingResults.frame(rgbaMat,capturedAt,ticket)
                    if(timingLabel!=0 && ticket!=null) mainHandler.post {
                        if(!closing) swing.feedback(timingLabel-2,true,ticket)
                    }
                    if (recorder != null) {
                        val recordStart = SystemClock.elapsedRealtimeNanos()
                        recordFrame(rgbaMat, detection)
                        recordingNs += SystemClock.elapsedRealtimeNanos() - recordStart
                    }
                    detection
                } finally { rgbaMat.release() }
                if (closing || !isTrackingActive) return@setOnImageAvailableListener
                frameCount++
                if (fpsStart == 0L) fpsStart = now
                if (now - fpsStart >= 1000) {
                    val fps = (frameCount * 1000L / (now - fpsStart)).toInt()
                    val samples = frameCount.coerceAtLeast(1) * 1_000_000.0
                    controlPanelView.updateFps(fps, analysisNs / samples, blurNs / samples,
                        modelNs / samples, recordingNs / samples)
                    frameCount = 0
                    analysisNs = 0L
                    blurNs = 0L
                    modelNs = 0L
                    recordingNs = 0L
                    fpsStart = now
                }
                latestHud.set(HudFrame(result, trackerEngine.sceneChanging, trackerEngine.detectedStrikeZone))
                if (pendingHud.compareAndSet(false, true)) mainHandler.post(renderHud)
                if (now - lastUi >= 100) {
                    lastUi = now
                    controlPanelView.updateTelemetry(result, trackerEngine.detectedStrikeZone, targetY,
                        trackerEngine.guessReading(capturedAt))
                }

            } catch (e: Exception) {
                if (!closing) handleFrameError("capture_frame", e)
            } finally {
                try { image.close() }
                catch (e: Exception) { if (!closing) CrashDiagnostics.recoverable("close_image", e) }
            }
        }, visionHandler)
    }

    private fun handleFrameError(stage: String, error: Exception) {
        CrashDiagnostics.recoverable(stage, error)
        // Discard stale observations; never fire a swing from a failed frame.
        latestHud.set(null)
        latestSwingFrame.set(null)
        try { trackerEngine.reset() }
        catch (e: Exception) { CrashDiagnostics.recoverable("tracker_reset", e) }
        mainHandler.post {
            if (!closing) {
                disarmSwing()
                hudView.updateDetection(null)
            }
        }
    }

    private fun disarmSwing() {
        isAutoSwingEnabled = false
        latestSwingFrame.set(null)
        mainHandler.removeCallbacks(deliverSwing)
        swingPostPending.set(false)
        if (::swing.isInitialized && swing.isEnabled) swing.setEnabled(false)
        if (::controlPanelView.isInitialized) controlPanelView.setAutoSwingChecked(false)
    }

    private fun chooseSwingTarget() {
        disarmSwing()
        val access = AutoSwingAccessibilityService.instance
        val pkg = access?.foregroundPackage
        if (pkg.isNullOrBlank() || pkg == packageName || pkg == "android" ||
            pkg.startsWith("com.android.")) {
            Toast.makeText(this, "접근성을 켜고 게임 화면으로 이동한 뒤 설정하세요", Toast.LENGTH_LONG).show()
            return
        }
        picker.show(pkg) { x, y ->
            if (AutoSwingAccessibilityService.instance?.foregroundPackage == pkg) {
                swing.saveTarget(x, y, pkg)
                Toast.makeText(this, "타격 버튼 위치 저장 완료", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "화면이 바뀌어 저장하지 않았습니다", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun toggleRecording() {
        if (recorder != null) { finishRecording(); return }
        val region = recordingRegion()
        val scale = minOf(1.0, 720.0 / region.width)
        recordWidth = ((region.width * scale).toInt() / 2 * 2).coerceAtLeast(2)
        recordHeight = ((region.height * scale).toInt() / 2 * 2).coerceAtLeast(2)
        val file = File(cacheDir, "LineTracker_${System.currentTimeMillis()}.mp4")
        recordingFile = file
        recorder = ScreenRecorder(file, recordWidth, recordHeight)
        val logFile = File(cacheDir, file.nameWithoutExtension + ".jsonl")
        diagnosticFile = logFile
        diagnostics = try {
            TrackingDiagnostics(logFile, android.graphics.Rect(region.x, region.y, region.x + region.width, region.y + region.height))
        } catch (e: Exception) {
            android.util.Log.w("BallTracker", "진단 파일 생성 실패", e)
            null
        }
        nextFrameNs = 0L
        controlPanelView.updateRecording(true)
    }

    private fun recordingRegion(): Rect {
        val ratio = trackerEngine.roiRatio
        val left = (screenWidth * ratio.left).toInt().coerceIn(0, screenWidth - 1)
        val top = (screenHeight * ratio.top).toInt().coerceIn(0, screenHeight - 1)
        val width = (screenWidth * ratio.width()).toInt().coerceIn(1, screenWidth - left)
        val height = (screenHeight * ratio.height()).toInt().coerceIn(1, screenHeight - top)
        return Rect(left, top, width, height)
    }

    private fun recordFrame(frame: Mat, detection: BallDetectionResult?) {
        val active = recorder ?: return
        val now = SystemClock.elapsedRealtimeNanos()
        if (now < nextFrameNs) return
        nextFrameNs = if (nextFrameNs == 0L || now - nextFrameNs > 50_000_000L) now + 25_000_000L else nextFrameNs + 25_000_000L
        val crop = Mat(frame, recordingRegion())
        val resized = Mat()
        val yuv = Mat()
        try {
            Imgproc.resize(crop, resized, Size(recordWidth.toDouble(), recordHeight.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
            Imgproc.cvtColor(resized, yuv, Imgproc.COLOR_RGBA2YUV_I420)
            val bytes = ByteArray(recordWidth * recordHeight * 3 / 2)
            yuv.get(0, 0, bytes)
            active.offer(bytes, now)
            diagnostics?.write(now, detection, trackerEngine.candidateCount, trackerEngine.sceneChanging)
        } finally { crop.release(); resized.release(); yuv.release() }
    }

    private fun finishRecording() {
        val active = recorder ?: return
        val file = recordingFile
        val logFile = diagnosticFile
        diagnostics?.close()
        diagnostics = null
        diagnosticFile = null
        recorder = null
        recordingFile = null
        if (::controlPanelView.isInitialized) controlPanelView.updateRecording(false)
        Thread {
            active.finish()
            if (file != null && file.exists() && file.length() > 0) {
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 29) {
                        val values = ContentValues().apply {
                            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/LineTracker")
                            put(MediaStore.Video.Media.IS_PENDING, 1)
                        }
                        val resolver = contentResolver
                        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                            ?: error("저장 위치 생성 실패")
                        try {
                            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
                            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
                        } catch (e: Exception) { resolver.delete(uri, null, null); throw e }
                    } else {
                        val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_MOVIES) ?: filesDir
                        dir.mkdirs()
                        file.copyTo(File(dir, file.name), overwrite = true)
                    }
                    file.delete()
                    if (logFile != null && logFile.exists()) {
                        try { saveDiagnostics(logFile) } catch (e: Exception) {
                            android.util.Log.w("BallTracker", "진단 파일 저장 실패", e)
                            Handler(Looper.getMainLooper()).post { Toast.makeText(this, "진단 파일 저장 실패", Toast.LENGTH_LONG).show() }
                        }
                    }
                    Handler(Looper.getMainLooper()).post { Toast.makeText(this, "녹화 영상 저장 완료", Toast.LENGTH_LONG).show() }
                } catch (e: Exception) {
                    android.util.Log.e("BallTracker", "영상 저장 실패", e)
                    Handler(Looper.getMainLooper()).post { Toast.makeText(this, "영상 저장 실패", Toast.LENGTH_LONG).show() }
                }
            } else {
                Handler(Looper.getMainLooper()).post { Toast.makeText(this, "녹화 실패", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun resultAction(action: Int) {
        fun message(text: String) {
            mainHandler.post { if (!closing) Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
        }
        when (action) {
            0 -> picker.showPrompt("최종 판정 글자 영역의 왼쪽 위를 누르세요") { x0, y0 ->
                picker.showPrompt("같은 영역의 오른쪽 아래를 누르세요") { x1, y1 ->
                    if (x1 <= x0 || y1 <= y0) message("영역 순서를 확인하세요")
                    else {
                        visionHandler.post { results.setRegion(x0,y0,x1,y1) }
                        message("영역 저장 요청 완료 · 볼/스트라이크 화면을 각각 등록하세요")
                    }
                }
            }
            1, 2 -> {
                visionHandler.post { results.armCapture(action) }
                message("지정 영역을 즉시 등록합니다. 실제 ${if(action==1) "볼" else "스트라이크"} 결과가 보일 때 누르세요")
            }
            4 -> picker.showPrompt("타격 타이밍 표시의 왼쪽 위를 누르세요") { x0,y0 ->
                picker.showPrompt("같은 타이밍 표시의 오른쪽 아래를 누르세요") { x1,y1 ->
                    if(x1<=x0||y1<=y0) message("영역 순서를 확인하세요")
                    else { visionHandler.post { timingResults.setRegion(x0,y0,x1,y1) }
                        message("빠름/정확/늦음 화면을 각각 등록하세요") }
                }
            }
            5,6,7 -> {
                visionHandler.post { timingResults.arm(action-4) }
                message("실제 타격 판정 글자가 보일 때 등록하세요")
            }
            8 -> { swing.resetLearning(); visionHandler.post { trackerEngine.clearDeadlineLearning() }; message("타격 타이밍 학습 초기화") }
            3 -> visionHandler.post {
                val copy = results.snapshot()
                if (copy == null) message("내보낼 투구 데이터가 없습니다")
                else Thread {
                    try { saveDiagnostics(copy); message("Download/LineTracker에 저장했습니다") }
                    catch (_: Exception) { message("내보내기 실패") }
                }.start()
            }
        }
    }

    private fun saveDiagnostics(file: File) {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                put(MediaStore.Downloads.MIME_TYPE, "application/x-ndjson")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/LineTracker")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("진단 저장 위치 생성 실패")
            try {
                contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
                contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { contentResolver.delete(uri, null, null); throw e }
        } else {
            val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS) ?: filesDir
            dir.mkdirs()
            file.copyTo(File(dir, file.name), overwrite = true)
        }
        file.delete()
    }

    private fun startForegroundNotification() {
        val channelId = "ball_tracker_channel"
        val channel = NotificationChannel(channelId, "야구공 추적 알림", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val notification = Notification.Builder(this, channelId)
            .setContentTitle("야구공 추적 실행 중")
            .setContentText("실시간 공 궤적 및 스트라이크/볼 분석 중")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        startForeground(1001, notification)
    }

    override fun onDestroy() {
        closing = true
        isTrackingActive = false
        isAutoSwingEnabled = false
        latestHud.set(null)
        latestSwingFrame.set(null)
        mainHandler.removeCallbacks(renderHud)
        mainHandler.removeCallbacks(deliverSwing)
        if (::picker.isInitialized) picker.close()
        if (::swing.isInitialized) swing.close { file -> saveDiagnostics(file) }
        super.onDestroy()
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        mediaProjection?.stop()
        if (::visionHandler.isInitialized) visionHandler.post {
            try { finishRecording() }
            catch (e: Exception) { CrashDiagnostics.recoverable("finish_recording", e) }
            try {
                results.close()?.let { file -> Thread {
                    try { saveDiagnostics(file) } catch (e: Exception) {
                        android.util.Log.w("AutoResults", "Final export failed", e)
                    }
                }.start() }
            } catch (e: Exception) { CrashDiagnostics.recoverable("close_results", e) }
            try { imageReader?.close() }
            catch (e: Exception) { CrashDiagnostics.recoverable("close_reader", e) }
            try { if (::timingResults.isInitialized) timingResults.close() } catch (_:Exception) {}
            try { if (::trackerEngine.isInitialized) trackerEngine.close() }
            catch (e: Exception) { CrashDiagnostics.recoverable("close_tracker", e) }
            finally { visionThread.quitSafely() }
        }
        if (::hudView.isInitialized) windowManager.removeView(hudView)
        if (::controlPanelView.isInitialized) windowManager.removeView(controlPanelView)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}


