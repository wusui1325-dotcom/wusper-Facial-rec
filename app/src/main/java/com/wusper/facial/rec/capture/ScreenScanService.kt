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
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import com.wusper.facial.rec.R
import com.wusper.facial.rec.model.DetectionMath
import com.wusper.facial.rec.state.ScannerState
import com.wusper.facial.rec.ui.MainActivity
import java.nio.ByteBuffer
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
        private const val NOTIF_UPDATE_THROTTLE_MS = 1200L
        private const val METRICS_CHECK_INTERVAL_MS = 1000L
        private const val IDLE_KEEPALIVE_MS = 450L
        private const val FRAME_DIFF_THRESHOLD = 2.2f
        private const val FP_GRID = 12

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
    private var powerManager: PowerManager? = null

    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDpi = 420
    private var captureWidth = 288
    private var captureHeight = 576
    private var activeMaxEdge = 576

    // Pre-allocated zero-GC bitmap buffers
    private var paddedBitmap: Bitmap? = null
    private var inferenceBitmap: Bitmap? = null
    private var inferenceCanvas: Canvas? = null
    private val srcCropRect = Rect()
    private val dstCropRect = Rect()

    // Sparse 12x12 luma fingerprint for ultra-fast static-screen power saving
    private var prevFingerprint = IntArray(FP_GRID * FP_GRID)
    private var currFingerprint = IntArray(FP_GRID * FP_GRID)
    private var hasPrevFingerprint = false
    private var lastInferenceMs = 0L
    private var lastMetricsCheckMs = 0L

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
            val mode = ScannerState.performanceMode.value
            val isScreenOn = powerManager?.isInteractive ?: true

            if (!isScreenOn) {
                // Sleep gently when screen is off to save 100% inference power
                ScannerState.setIdleSaving(true)
                workerHandler?.postDelayed(this, 500L)
                return
            }

            workerHandler?.postDelayed(this, mode.scanIntervalMs)

            if (ScannerState.isPaused.value) return

            val now = SystemClock.elapsedRealtime()
            if (now - lastMetricsCheckMs >= METRICS_CHECK_INTERVAL_MS || mode.maxCaptureEdge != activeMaxEdge) {
                lastMetricsCheckMs = now
                checkScreenMetricsOrModeChange(mode.maxCaptureEdge)
            }

            processLatestFrame(now)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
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
                hasPrevFingerprint = false
                detector?.resetTracking()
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

        val thread = HandlerThread("WusperScreenScan", Process.THREAD_PRIORITY_MORE_FAVORABLE).apply {
            start()
        }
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

        projection.registerCallback(projectionCallback, handler)
        mediaProjection = projection
        detector = HumanDetector()
        hasPrevFingerprint = false

        activeMaxEdge = ScannerState.performanceMode.value.maxCaptureEdge
        readScreenMetrics(activeMaxEdge)
        createVirtualDisplayAndReader(projection)

        isRunning.set(true)
        ScannerState.setPaused(false)
        ScannerState.setScanning(true)
        updateNotification(force = true)

        handler.post(scanTick)
    }

    private fun readScreenMetrics(maxEdge: Int) {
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
        val cap = DetectionMath.computeCaptureSize(screenWidth, screenHeight, maxEdge = maxEdge)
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

    private fun checkScreenMetricsOrModeChange(targetMaxEdge: Int) {
        val prevW = screenWidth
        val prevH = screenHeight
        val prevEdge = activeMaxEdge
        readScreenMetrics(targetMaxEdge)
        if (screenWidth != prevW || screenHeight != prevH || targetMaxEdge != prevEdge) {
            activeMaxEdge = targetMaxEdge
            hasPrevFingerprint = false
            val proj = mediaProjection ?: return
            createVirtualDisplayAndReader(proj)
        }
    }

    private fun sampleLumaFingerprint(
        buffer: ByteBuffer,
        width: Int,
        height: Int,
        pixelStride: Int,
        rowStride: Int,
        out: IntArray,
    ) {
        val limit = buffer.limit()
        var idx = 0
        for (gy in 0 until FP_GRID) {
            val y = ((gy + 0.5f) * height / FP_GRID).toInt().coerceIn(0, height - 1)
            val rowOff = y * rowStride
            for (gx in 0 until FP_GRID) {
                val x = ((gx + 0.5f) * width / FP_GRID).toInt().coerceIn(0, width - 1)
                val pos = rowOff + x * pixelStride
                if (pos + 2 < limit) {
                    val r = buffer.get(pos).toInt() and 0xFF
                    val g = buffer.get(pos + 1).toInt() and 0xFF
                    val b = buffer.get(pos + 2).toInt() and 0xFF
                    out[idx] = (r * 77 + g * 150 + b * 29) ushr 8
                } else {
                    out[idx] = 0
                }
                idx++
            }
        }
    }

    private fun processLatestFrame(nowMs: Long) {
        if (!isProcessing.compareAndSet(false, true)) return

        val reader = imageReader
        val currentDetector = detector
        if (reader == null || currentDetector == null) {
            isProcessing.set(false)
            return
        }

        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        }

        if (image == null) {
            isProcessing.set(false)
            return
        }

        var skipForStatic = false
        val readyBitmap: Bitmap? = try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride

            // Fast <0.1ms static-screen check to dramatically reduce power consumption
            sampleLumaFingerprint(buffer, captureWidth, captureHeight, pixelStride, rowStride, currFingerprint)
            if (hasPrevFingerprint && (nowMs - lastInferenceMs) < IDLE_KEEPALIVE_MS) {
                val diff = DetectionMath.computeFingerprintDiff(prevFingerprint, currFingerprint)
                if (diff < FRAME_DIFF_THRESHOLD) {
                    skipForStatic = true
                }
            }

            if (skipForStatic) {
                null
            } else {
                // Swap fingerprints with zero allocation
                val tmp = prevFingerprint
                prevFingerprint = currFingerprint
                currFingerprint = tmp
                hasPrevFingerprint = true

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
                    srcBmp
                } else {
                    val dstBmp = inferenceBitmap?.takeIf {
                        !it.isRecycled && it.width == captureWidth && it.height == captureHeight
                    } ?: Bitmap.createBitmap(captureWidth, captureHeight, Bitmap.Config.ARGB_8888).also {
                        inferenceBitmap?.recycle()
                        inferenceBitmap = it
                        inferenceCanvas = Canvas(it)
                    }
                    srcCropRect.set(0, 0, captureWidth, captureHeight)
                    dstCropRect.set(0, 0, captureWidth, captureHeight)
                    inferenceCanvas?.drawBitmap(srcBmp, srcCropRect, dstCropRect, null)
                    dstBmp
                }
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                image.close()
            } catch (_: Exception) {
            }
        }

        if (skipForStatic) {
            ScannerState.setIdleSaving(true)
            isProcessing.set(false)
            return
        }

        if (readyBitmap == null) {
            isProcessing.set(false)
            return
        }

        ScannerState.setIdleSaving(false)
        lastInferenceMs = nowMs
        val startMs = SystemClock.elapsedRealtime()
        val dstW = screenWidth
        val dstH = screenHeight
        val detectFaces = ScannerState.detectFaces.value
        val detectBodies = ScannerState.detectBodies.value
        val drawSkeleton = ScannerState.drawSkeleton.value

        currentDetector.detect(
            bitmap = readyBitmap,
            screenWidth = dstW,
            screenHeight = dstH,
            detectFaces = detectFaces,
            detectBodies = detectBodies,
            drawSkeleton = drawSkeleton,
        ) { boxes, skeleton ->
            if (isRunning.get() && !ScannerState.isPaused.value) {
                val elapsed = SystemClock.elapsedRealtime() - startMs
                ScannerState.updateDetections(boxes, skeleton, elapsed)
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
        val mode = ScannerState.performanceMode.value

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
            "點擊「繼續」恢復即時掃描"
        } else {
            "${mode.label} ${mode.scanIntervalMs}ms · 目標：$count · ${latency}ms"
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

        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null

        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null

        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {}
        mediaProjection = null

        detector?.close()
        detector = null

        paddedBitmap?.recycle()
        paddedBitmap = null
        inferenceBitmap?.recycle()
        inferenceBitmap = null
        inferenceCanvas = null
        hasPrevFingerprint = false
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
