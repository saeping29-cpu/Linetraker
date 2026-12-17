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
    @Volatile private var isTrackingActive = false
    @Volatile private var isAutoSwingEnabled = false

    override fun onCreate() {
        super.onCreate()
        OpenCVLoader.initLocal()

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = resources.displayMetrics
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        trackerEngine = BallTrackerEngine(screenWidth, screenHeight)

        visionThread = HandlerThread("BallVisionThread", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
        visionHandler = Handler(visionThread.looper)

        setupOverlayHud()
        setupFloatingControlPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>("DATA") ?: return START_NOT_STICKY

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        if (mediaProjection != null) return START_NOT_STICKY
        mediaProjection = mpManager.getMediaProjection(resultCode, data)
        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, Handler(Looper.getMainLooper()))
        if (mediaProjection == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startScreenCapture()
        return START_NOT_STICKY
    }

    private fun setupOverlayHud() {
        hudView = BallOverlayHudView(this)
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
        }
        windowManager.addView(hudView, params)
    }

    private fun setupFloatingControlPanel() {
        val panelParams = WindowManager.LayoutParams(
            (screenWidth * 0.28f).toInt().coerceAtLeast(480),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (screenWidth * 0.69f).toInt().coerceAtMost((screenWidth - (screenWidth * 0.28f).toInt().coerceAtLeast(480)).coerceAtLeast(0))
            y = 40
        }

        controlPanelView = FloatingControlPanelView(
            context = this,
            windowManager = windowManager,
            layoutParams = panelParams,
            onToggleTracking = { active ->
                isTrackingActive = active
                if (!active) {
                    visionHandler.post { trackerEngine.reset() }
                    hudView.updateDetection(null)
                }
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

                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * screenWidth

                val paddedWidth = screenWidth + rowPadding / pixelStride
                val rgbaMat = Mat(screenHeight, paddedWidth, CvType.CV_8UC4, buffer)

                val result = try {
                    trackerEngine.processFrame(rgbaMat, SystemClock.elapsedRealtime())
                } finally {
                    rgbaMat.release()
                }

                hudView.post { if (isTrackingActive) hudView.updateDetection(result) }
                controlPanelView.updateTelemetry(result)

                if (isAutoSwingEnabled && result != null && result.shouldTriggerSwing && result.isStrikePredicted) {
                    Handler(Looper.getMainLooper()).post {
                        if (isTrackingActive && isAutoSwingEnabled) {
                            AutoSwingAccessibilityService.instance?.performSwingTap(
                                x = screenWidth * 0.80f,
                                y = screenHeight * 0.75f
                            )
                        }
                    }
                }
            } finally {
                image.close()
            }
        }, visionHandler)
    }

    private fun startForegroundNotification() {
        val channelId = "ball_tracker_channel"
        val channel = NotificationChannel(channelId, "Ball Tracker", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

        val notification = Notification.Builder(this, channelId)
            .setContentTitle("Ball Tracker 실행 중")
            .setContentText("실시간 공 궤적 및 스트라이크/볼 분석 중")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()

        startForeground(1001, notification)
    }

    override fun onDestroy() {
        super.onDestroy()
        isTrackingActive = false
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        mediaProjection?.stop()
        if (::visionHandler.isInitialized) {
            visionHandler.post {
                trackerEngine.close()
                imageReader?.close()
                visionThread.quitSafely()
            }
        } else {
            imageReader?.close()
        }
        if (::hudView.isInitialized) windowManager.removeView(hudView)
        if (::controlPanelView.isInitialized) windowManager.removeView(controlPanelView)
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
