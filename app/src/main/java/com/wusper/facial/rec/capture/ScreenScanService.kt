package com.wusper.facial.rec.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.wusper.facial.rec.R
import com.wusper.facial.rec.model.DetectionMath
import com.wusper.facial.rec.state.ScannerState
import com.wusper.facial.rec.ui.MainActivity
import java.util.concurrent.atomic.AtomicBoolean

class ScreenScanService : Service() {

    companion object {
        const val ACTION_START = "com.wusper.facial.rec.action.START"
        const val ACTION_STOP = "com.wusper.facial.rec.action.STOP"
        const val ACTION_TOGGLE_PAUSE = "com.wusper.facial.rec.action.TOGGLE_PAUSE"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        private const val CHANNEL_ID = "wusper_facial_rec_scan"
        private const val NOTIFICATION_ID = 1001
        private const val NOTIF_UPDATE_THROTTLE_MS = 1000L

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenScanService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenScanService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var detector: HumanDetector? = null

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDpi = 420
    private var captureWidth = 360
    private var captureHeight = 640

    private var paddedBitmap: Bitmap? = null

    private val isProcessing = AtomicBoolean(false)
    private val isRunning = AtomicBoolean(false)
    private var lastNotifUpdateMs = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopScanningAndSelf()
        }
    }

    private val scanTick = object : Runnable {
        override fun run() {
            if (!isRunning.get()) return
            val intervalMs = ScannerState.scanIntervalMs.value
            workerHandler?.postDelayed(this, intervalMs)

            if (ScannerState.isPaused.value) return
            checkScreenRotation()
            processLatestFrame()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopScanningAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                val nextPaused = !ScannerState.isPaused.value
                ScannerState.setPaused(nextPaused)
                updateNotification(force = true)
                return START_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopScanningAndSelf()
                    return START_NOT_STICKY
                }

                startForegroundCompat()
                startCapturePipeline(resultCode, resultData)
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapturePipeline(resultCode: Int, data: Intent) {
        releaseCaptureResources()

        val thread = HandlerThread("WusperScreenScan").apply { start() }
        val handler = Handler(thread.looper)
        workerThread = thread
        workerHandler = handler

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data)
        if (projection == null) {
            stopScanningAndSelf()
            return
        }

        // Android 14+ requires registering a callback BEFORE createVirtualDisplay
        projection.registerCallback(projectionCallback, handler)
        mediaProjection = projection
        detector = HumanDetector()

        readScreenMetrics()
        createVirtualDisplayAndReader(projection)

        isRunning.set(true)
        ScannerState.setPaused(false)
        ScannerState.setScanning(true)
        updateNotification(force = true)

        handler.post(scanTick)
    }

    private fun readScreenMetrics() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDpi = resources.displayMetrics.densityDpi
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            screenWidth = dm.widthPixels
            screenHeight = dm.heightPixels
            screenDpi = dm.densityDpi
        }
        val cap = DetectionMath.computeCaptureSize(screenWidth, screenHeight, maxEdge = 640)
        captureWidth = cap.width
        captureHeight = cap.height
    }

    private fun createVirtualDisplayAndReader(projection: MediaProjection) {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null

        val reader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2,
        )
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "WusperFacialRecCapture",
            captureWidth,
            captureHeight,
            screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            workerHandler,
        )
    }

    private fun checkScreenRotation() {
        val prevW = screenWidth
        val prevH = screenHeight
        readScreenMetrics()
        if (screenWidth != prevW || screenHeight != prevH) {
            val proj = mediaProjection ?: return
            createVirtualDisplayAndReader(proj)
        }
    }

    private fun processLatestFrame() {
        if (!isProcessing.compareAndSet(false, true)) return

        val reader = imageReader
        val currentDetector = detector
        if (reader == null || currentDetector == null) {
            isProcessing.set(false)
            return
        }

        val startMs = SystemClock.elapsedRealtime()
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        }

        if (image == null) {
            isProcessing.set(false)
            return
        }

        val bitmap: Bitmap? = try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth
            val paddedWidth = captureWidth + rowPadding / pixelStride

            val srcBmp = paddedBitmap?.takeIf {
                !it.isRecycled && it.width == paddedWidth && it.height == captureHeight
            } ?: Bitmap.createBitmap(paddedWidth, captureHeight, Bitmap.Config.ARGB_8888).also {
                paddedBitmap?.recycle()
                paddedBitmap = it
            }

            buffer.rewind()
            srcBmp.copyPixelsFromBuffer(buffer)

            if (paddedWidth == captureWidth) {
                srcBmp.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                Bitmap.createBitmap(srcBmp, 0, 0, captureWidth, captureHeight)
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                image.close()
            } catch (_: Exception) {
            }
        }

        if (bitmap == null) {
            isProcessing.set(false)
            return
        }

        val dstW = screenWidth
        val dstH = screenHeight
        val detectFaces = ScannerState.detectFaces.value
        val detectBodies = ScannerState.detectBodies.value

        currentDetector.detect(
            bitmap = bitmap,
            screenWidth = dstW,
            screenHeight = dstH,
            detectFaces = detectFaces,
            detectBodies = detectBodies,
        ) { boxes ->
            try {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            } catch (_: Exception) {
            }

            if (isRunning.get() && !ScannerState.isPaused.value) {
                val elapsed = SystemClock.elapsedRealtime() - startMs
                ScannerState.updateDetections(boxes, elapsed)
                updateNotification(force = false)
            }
            isProcessing.set(false)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "畫面掃描控制",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "顯示即時掃描狀態並提供快速暫停與停止控制"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val paused = ScannerState.isPaused.value
        val count = ScannerState.targetCount.value
        val latency = ScannerState.lastLatencyMs.value

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val togglePauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenScanService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenScanService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = if (paused) "Wusper Facial Rec（已暫停）" else "Wusper Facial Rec 掃描中"
        val text = if (paused) {
            "點擊「繼續」恢復每 0.05 秒掃描"
        } else {
            "每 0.05 秒掃描 · 目標：$count · ${latency}ms"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_scan)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(0, if (paused) "繼續" else "暫停", togglePauseIntent)
            .addAction(0, "停止", stopIntent)
            .build()
    }

    private fun updateNotification(force: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastNotifUpdateMs < NOTIF_UPDATE_THROTTLE_MS) return
        lastNotifUpdateMs = now
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun releaseCaptureResources() {
        isRunning.set(false)
        workerHandler?.removeCallbacks(scanTick)
        workerHandler = null
        workerThread?.quitSafely()
        workerThread = null

        try {
            virtualDisplay?.release()
        } catch (_: Exception) {
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null

        detector?.close()
        detector = null

        paddedBitmap?.recycle()
        paddedBitmap = null
        isProcessing.set(false)
    }

    private fun stopScanningAndSelf() {
        releaseCaptureResources()
        ScannerState.setScanning(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onDestroy() {
        releaseCaptureResources()
        ScannerState.setScanning(false)
        super.onDestroy()
    }
}
