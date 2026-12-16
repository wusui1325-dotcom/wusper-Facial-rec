package com.wusper.facial.rec.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.wusper.facial.rec.state.ScannerState

class OverlayAccessibilityService : AccessibilityService() {

    private var windowManager: WindowManager? = null
    private var overlayView: DetectionOverlayView? = null

    private val overlayListener: () -> Unit = {
        overlayView?.postInvalidate()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        ScannerState.setAccessibilityEnabled(true)
        attachOverlay()
        ScannerState.addOverlayListener(overlayListener)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Overlay-only accessibility service; no event content inspection needed.
    }

    override fun onInterrupt() {
        // Nothing to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        detachOverlay()
        ScannerState.setAccessibilityEnabled(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        detachOverlay()
        ScannerState.setAccessibilityEnabled(false)
        super.onDestroy()
    }

    private fun attachOverlay() {
        if (overlayView != null) return
        val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
        val view = DetectionOverlayView(this)

        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            // Explicitly ensure zero dimming and full non-faded pass-through clarity
            dimAmount = 0f
            alpha = 1.0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            wm.addView(view, params)
            windowManager = wm
            overlayView = view
        } catch (_: Exception) {
            overlayView = null
        }
    }

    private fun detachOverlay() {
        ScannerState.removeOverlayListener(overlayListener)
        val view = overlayView
        val wm = windowManager
        overlayView = null
        windowManager = null
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {
                try {
                    wm.removeView(view)
                } catch (_: Exception) {
                }
            }
        }
    }
}
