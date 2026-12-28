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

    private enum class CameraState { STANDBY, ZONE_UI_VISIBLE, PITCH_WINDOW }

    // Accessed only on the vision thread.
    private var state = CameraState.STANDBY
    private var zoneVisibleSinceMs = -1L
    private var armedForPitch = false
    private var pitchStartedMs = 0L
    private var pitchLatchUntilMs = 0L
    private var cooldownUntilMs = 0L
    private val postSwingCooldownMs = 700L

    private data class CameraDecision(
        val started: Boolean = false,
        val ended: Boolean = false,
        val cut: Boolean = false
    )

    private fun resetCamera() {
        state = CameraState.STANDBY
        zoneVisibleSinceMs = -1L
        armedForPitch = false
        pitchStartedMs = 0L
        pitchLatchUntilMs = 0L
        cooldownUntilMs = 0L
        battingScreenDetector.reset()
    }

    private fun updateCamera(now: Long, cells: Int, changed: Int): CameraDecision {
        if (state == CameraState.PITCH_WINDOW) {
            val elapsed = now - pitchStartedMs
            // Keep the pitch gate open through the windup, release, and ball flight.
            // A camera transition is only trusted after the first 1.4 s, when the
            // pitch should already be at the plate or transitioning to the result view.
            val cut = elapsed >= 1_400L && changed >= 45
            if (cut || elapsed >= 1_800L) {
                state = CameraState.STANDBY
                armedForPitch = false
                zoneVisibleSinceMs = -1L
                pitchLatchUntilMs = 0L
                cooldownUntilMs = now + postSwingCooldownMs
                return CameraDecision(ended = true, cut = cut)
            }
            // No UI-color transitions are accepted during the latch or the
            // remainder of the pitch window.
            if (now < pitchLatchUntilMs) return CameraDecision()
            return CameraDecision()
        }
        if (now < cooldownUntilMs) return CameraDecision()
        if (state == CameraState.ZONE_UI_VISIBLE && armedForPitch && cells <= 2) {
            state = CameraState.PITCH_WINDOW
            pitchStartedMs = now
            pitchLatchUntilMs = now + 500L
            armedForPitch = false
            zoneVisibleSinceMs = -1L
            return CameraDecision(started = true)
        }
        // Three stable colored cells are enough to arm the cue; requiring five
        // made the batting window disappear on partially occluded/low-res UI.
        if (cells >= 3) {
            if (zoneVisibleSinceMs < 0L) zoneVisibleSinceMs = now
            state = CameraState.ZONE_UI_VISIBLE
            if (now - zoneVisibleSinceMs >= 180L) armedForPitch = true
        } else if (!armedForPitch || cells <= 2) {
            state = CameraState.STANDBY
            zoneVisibleSinceMs = -1L
            armedForPitch = false
        }
        return CameraDecision()
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private lateinit var windowManager: WindowManager
    private lateinit var hudView: BallOverlayHudView
    private lateinit var controlPanelView: FloatingControlPanelView
    private lateinit var trackerEngine: BallTrackerEngine
    private val battingScreenDetector = BattingScreenDetector()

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
    private var lastUi = 0L
    @Volatile private var cameraState = "STANDBY"
    @Volatile private var pitchWindowActive = false
    @Volatile private var pitchGeneration = 0L
    private val pendingHud = AtomicBoolean(false)
    private val latestHud = AtomicReference<Pair<BallDetectionResult?, Boolean>?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val renderHud = Runnable {
        val latest = latestHud.getAndSet(null)
        pendingHud.set(false)
        if (isTrackingActive && latest != null) {
            // Keep the configured ROI and strike-zone guides visible in every camera state.
            hudView.showRoiGuide = true
            hudView.updateDetection(latest.first)
        }
    }
    @Volatile private var isTrackingActive = true
    @Volatile private var isAutoSwingEnabled = false

    override fun onCreate() {
        super.onCreate()
        // A foreground service must promote itself promptly after startForegroundService().
        // Do this before OpenCV initialization and overlay setup, which can be slow on tablets.
        startForegroundNotification()
        OpenCVLoader.initLocal()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        trackerEngine = BallTrackerEngine(screenWidth, screenHeight)
        val prefs = getSharedPreferences("tracking_region", MODE_PRIVATE)
        val oldDefault = android.graphics.RectF(0.41f, 0.30f, 0.59f, 0.75f)
        val newDefault = android.graphics.RectF(0.42f, 0.24f, 0.58f, 0.75f)
        val hasSavedRegion = prefs.contains("left") && prefs.contains("top") &&
            prefs.contains("right") && prefs.contains("bottom")
        val savedRegion = android.graphics.RectF(
            prefs.getFloat("left", oldDefault.left), prefs.getFloat("top", oldDefault.top),
            prefs.getFloat("right", oldDefault.right), prefs.getFloat("bottom", oldDefault.bottom)
        )
        // Only migrate complete historical defaults. Preserve calibrated regions.
        fun matches(a: android.graphics.RectF, b: android.graphics.RectF): Boolean =
            kotlin.math.abs(a.left - b.left) < 0.002f &&
                kotlin.math.abs(a.top - b.top) < 0.002f &&
                kotlin.math.abs(a.right - b.right) < 0.002f &&
                kotlin.math.abs(a.bottom - b.bottom) < 0.002f
        val priorDefault = android.graphics.RectF(0.36f, 0.05f, 0.64f, 0.82f)
        val priorWideDefault = android.graphics.RectF(0.36f, 0.19f, 0.64f, 0.92f)
        val migrate = hasSavedRegion && (matches(savedRegion, oldDefault) ||
            matches(savedRegion, priorDefault) || matches(savedRegion, priorWideDefault))
        val region = if (!hasSavedRegion || migrate) newDefault else savedRegion
        if (migrate) prefs.edit()
            .putFloat("left", newDefault.left).putFloat("top", newDefault.top)
            .putFloat("right", newDefault.right).putFloat("bottom", newDefault.bottom).apply()
        if (region.left >= 0 && region.top >= 0 && region.right <= 1 && region.bottom <= 1 &&
            region.width() >= 0.05f && region.height() >= 0.05f) trackerEngine.roiRatio = region

        visionThread = HandlerThread("BallVisionThread", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        visionHandler = Handler(visionThread.looper)

        setupOverlayHud()
        setupFloatingControlPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        hudView.strikeZoneRatio = android.graphics.RectF(trackerEngine.strikeZoneRatio)
        hudView.swingTriggerYRatio = trackerEngine.swingTriggerYRatio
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
                isTrackingActive = false
                visionHandler.post {
                    resetCamera()
                    pitchGeneration++
                    trackerEngine.reset()
                }
                latestHud.set(null)
                hudView.updateDetection(null)
                hudView.visibility = if (active) android.view.View.VISIBLE else android.view.View.GONE
                isTrackingActive = active
            },
            onSwingYChanged = { ratio ->
                visionHandler.post { trackerEngine.swingTriggerYRatio = ratio }
                hudView.swingTriggerYRatio = ratio
                hudView.postInvalidate()
            },
            onLatencyChanged = { ms ->
                visionHandler.post { trackerEngine.latencyOffsetMs = ms }
            },
            onAutoSwingToggled = { enabled ->
                isAutoSwingEnabled = enabled
            },
            onRecordToggle = { visionHandler.post { toggleRecording() } },
            onAdjustRegion = {
                RegionCalibrationDialog.show(this, android.graphics.RectF(hudView.roiRatio)) { region ->
                    val copy = android.graphics.RectF(region)
                    hudView.roiRatio = android.graphics.RectF(copy)
                    hudView.postInvalidate()
                    getSharedPreferences("tracking_region", MODE_PRIVATE).edit()
                        .putFloat("left", copy.left).putFloat("top", copy.top)
                        .putFloat("right", copy.right).putFloat("bottom", copy.bottom).apply()
                    visionHandler.post {
                        if (recorder != null) finishRecording()
                        trackerEngine.roiRatio = copy
                        trackerEngine.reset()
                    }
                }
            },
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
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (!isTrackingActive) return@setOnImageAvailableListener

                val now = SystemClock.elapsedRealtime()
                val scene = battingScreenDetector.observe(image, now)
                val decision = updateCamera(now, scene.coloredCells, scene.changed)
                val active = state == CameraState.PITCH_WINDOW
                if (decision.started) {
                    trackerEngine.beginPitch()
                    pitchGeneration++
                }
                if (decision.ended) pitchGeneration++
                pitchWindowActive = active
                cameraState = state.name

                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * screenWidth

                val paddedWidth = screenWidth + rowPadding / pixelStride
                val rgbaMat = Mat(screenHeight, paddedWidth, CvType.CV_8UC4, buffer)

                val result = try {
                    val detection = trackerEngine.processFrame(
                        rgbaMat, now, allowSwing = active && isAutoSwingEnabled,
                        trackingEnabled = active, externalStatus = cameraState,
                        sceneChange = decision.cut
                    )
                    recordFrame(rgbaMat, detection, cameraState == CameraState.ZONE_UI_VISIBLE.name,
                        scene.coloredCells, scene.changed)
                    detection
                } finally { rgbaMat.release() }
                frameCount++
                if (fpsStart == 0L) fpsStart = now
                if (now - fpsStart >= 1000) {
                    controlPanelView.updateFps((frameCount * 1000L / (now - fpsStart)).toInt())
                    frameCount = 0
                    fpsStart = now
                }
                latestHud.set(result to (!active))
                if (pendingHud.compareAndSet(false, true)) mainHandler.post(renderHud)
                if (now - lastUi >= 100) {
                    lastUi = now
                    controlPanelView.updateTelemetry(result, trackerEngine.candidateReport, cameraState, pitchWindowActive)
                }

                if (isAutoSwingEnabled && result != null && result.shouldTriggerSwing && result.isStrikePredicted) {
                    val expectedGeneration = pitchGeneration
                    val delay = result.swingDelayMs.coerceIn(0L, 65L)
                    mainHandler.postDelayed({
                        if (isTrackingActive && isAutoSwingEnabled &&
                            expectedGeneration == pitchGeneration && pitchWindowActive) {
                            AutoSwingAccessibilityService.instance?.performSwingTap(
                                x = screenWidth * 0.80f, y = screenHeight * 0.75f
                            )
                        }
                    }, delay)
                }
            } finally {
                image.close()
            }
        }, visionHandler)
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
        val width = (screenWidth * ratio.right).toInt().coerceIn(left + 1, screenWidth) - left
        val height = (screenHeight * ratio.bottom).toInt().coerceIn(top + 1, screenHeight) - top
        return Rect(left, top, width, height)
    }

    private fun recordFrame(
        frame: Mat,
        detection: BallDetectionResult?,
        zoneUiVisible: Boolean,
        zoneUiColoredCells: Int,
        sceneChangedSamples: Int
    ) {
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
            diagnostics?.write(
                now,
                detection,
                trackerEngine.candidateReport,
                trackerEngine.sceneChanging,
                cameraState,
                pitchWindowActive,
                zoneUiVisible,
                zoneUiColoredCells,
                sceneChangedSamples
            )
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
        super.onDestroy()
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        mediaProjection?.stop()
        visionHandler.post {
            finishRecording()
            imageReader?.close()
            trackerEngine.close()
            visionThread.quitSafely()
        }
        if (::hudView.isInitialized) windowManager.removeView(hudView)
        if (::controlPanelView.isInitialized) windowManager.removeView(controlPanelView)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
