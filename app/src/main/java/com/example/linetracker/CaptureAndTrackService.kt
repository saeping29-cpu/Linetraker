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
import org.opencv.android.OpenCVLoader
import org.opencv.core.CvType
import org.opencv.core.Mat

/** Captures frames without creating any application overlay windows. */
class CaptureAndTrackService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private lateinit var engine: BallTrackerEngine
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())
    private var width = 0
    private var height = 0
    @Volatile private var autoTap = false
    @Volatile private var running = false
    private var lastNotice = 0L

    override fun onCreate() {
        super.onCreate()
        val metrics = resources.displayMetrics
        width = metrics.widthPixels
        height = metrics.heightPixels
        thread = HandlerThread("BallVisionThread").apply { start() }
        worker = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_TOGGLE -> {
                autoTap = !autoTap
                if (!running) { stopSelf(); return START_NOT_STICKY }
                notifyStatus(null)
                return START_NOT_STICKY
            }
        }
        if (projection != null) return START_NOT_STICKY
        val data = intent?.getParcelableExtra<Intent>("DATA")
        val result = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED)
        if (data == null || result != Activity.RESULT_OK) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTICE_ID, buildNotice(null))
            check(OpenCVLoader.initLocal()) { "OpenCV initialization failed" }
            engine = BallTrackerEngine(width, height)
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(result, data)
            checkNotNull(projection).registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { stopSelf() }
            }, main)
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            display = projection?.createVirtualDisplay(
                "BallCapture", width, height, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, worker
            )
            running = true
            reader?.setOnImageAvailableListener({ source ->
                if (!running) return@setOnImageAvailableListener
                val image = try { source.acquireLatestImage() } catch (_: IllegalStateException) { null }
                if (image != null) {
                    try {
                        val plane = image.planes[0]
                        val paddedWidth = plane.rowStride / plane.pixelStride
                        val frame = Mat(height, paddedWidth, CvType.CV_8UC4, plane.buffer)
                        val detection = try {
                            engine.processFrame(frame, SystemClock.elapsedRealtime())
                        } finally { frame.release() }
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastNotice >= 2000) {
                            lastNotice = now
                            main.post { if (running) notifyStatus(detection) }
                        }
                        if (autoTap && detection?.shouldTriggerSwing == true && detection.isStrikePredicted) {
                            main.post {
                                if (running && autoTap) AutoSwingAccessibilityService.instance?.performSwingTap(width * .80f, height * .75f)
                            }
                        }
                    } catch (e: RuntimeException) {
                        android.util.Log.e("BallTracker", "Frame processing failed", e)
                    } finally { image.close() }
                }
            }, worker)
        } catch (e: Exception) {
            android.util.Log.e("BallTracker", "Capture startup failed", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun buildNotice(detection: BallDetectionResult?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Ball Tracker", NotificationManager.IMPORTANCE_LOW))
        fun actionIntent(action: String, id: Int): PendingIntent = PendingIntent.getService(
            this, id, Intent(this, CaptureAndTrackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val verdict = when {
            detection == null -> "공 탐색 중"
            detection.isStrikePredicted -> "STRIKE"
            else -> "BALL"
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Ball Tracker · $verdict")
            .setContentText(if (autoTap) "자동 터치 켜짐" else "수동 조작 모드")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, if (autoTap) "자동 터치 끄기" else "자동 터치 켜기", actionIntent(ACTION_TOGGLE, 1)).build())
            .addAction(Notification.Action.Builder(null, "종료", actionIntent(ACTION_STOP, 2)).build())
            .build()
    }

    private fun notifyStatus(detection: BallDetectionResult?) {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTICE_ID, buildNotice(detection))
        } catch (_: SecurityException) { /* Notification permission may be denied. */ }
    }

    override fun onDestroy() {
        running = false
        autoTap = false
        reader?.setOnImageAvailableListener(null, null)
        display?.release()
        projection?.stop()
        if (::worker.isInitialized) {
            worker.post {
                if (::engine.isInitialized) engine.close()
                reader?.close()
                thread.quitSafely()
            }
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "ball_tracker_channel"
        private const val NOTICE_ID = 1001
        private const val ACTION_STOP = "com.example.linetracker.STOP"
        private const val ACTION_TOGGLE = "com.example.linetracker.TOGGLE"
    }
}
