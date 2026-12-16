package com.wusper.facial.rec.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.wusper.facial.rec.model.DetectedBox
import com.wusper.facial.rec.model.TargetKind
import com.wusper.facial.rec.state.ScannerState
import kotlin.math.min

class DetectionOverlayView(context: Context) : View(context) {

    private val density = resources.displayMetrics.density

    private val faceBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.parseColor("#00E5FF")
    }

    private val faceCornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.0f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#00E5FF")
    }

    private val personBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = Color.parseColor("#39FF14")
    }

    private val personCornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.0f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#39FF14")
    }

    private val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(185, 11, 15, 23)
    }

    private val tagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 11f * density
        isFakeBoldText = true
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        textSize = 11f * density
        isFakeBoldText = true
    }

    private val screenLoc = IntArray(2)
    private val tempRect = RectF()

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val scanning = ScannerState.isScanning.value
        val paused = ScannerState.isPaused.value
        val boxes = ScannerState.detectedBoxes.value

        if (!scanning || paused) return

        getLocationOnScreen(screenLoc)
        val offsetX = screenLoc[0].toFloat()
        val offsetY = screenLoc[1].toFloat()

        for (box in boxes) {
            drawBox(canvas, box, offsetX, offsetY)
        }

        if (ScannerState.showHud.value) {
            val text = "目標 ${boxes.size} · ${ScannerState.lastLatencyMs.value}ms"
            val padH = 8f * density
            val padV = 5f * density
            val tw = hudTextPaint.measureText(text)
            val fm = hudTextPaint.fontMetrics
            val th = fm.descent - fm.ascent
            val right = width - 12f * density
            val top = 40f * density
            tempRect.set(right - tw - padH * 2, top, right, top + th + padV * 2)
            canvas.drawRoundRect(tempRect, 6f * density, 6f * density, tagBgPaint)
            canvas.drawText(text, tempRect.left + padH, tempRect.top + padV - fm.ascent, hudTextPaint)
        }
    }

    private fun drawBox(canvas: Canvas, box: DetectedBox, offsetX: Float, offsetY: Float) {
        val l = box.left - offsetX
        val t = box.top - offsetY
        val r = box.right - offsetX
        val b = box.bottom - offsetY
        if (r <= l || b <= t) return

        val strokePaint = if (box.kind == TargetKind.FACE) faceBoxPaint else personBoxPaint
        val cornerPaint = if (box.kind == TargetKind.FACE) faceCornerPaint else personCornerPaint
        val radius = 6f * density

        tempRect.set(l, t, r, b)
        canvas.drawRoundRect(tempRect, radius, radius, strokePaint)

        // Crisp corner ticks
        val cornerLen = min(18f * density, min(r - l, b - t) * 0.25f)
        if (cornerLen >= 4f * density) {
            // Top-left
            canvas.drawLine(l, t + cornerLen, l, t, cornerPaint)
            canvas.drawLine(l, t, l + cornerLen, t, cornerPaint)
            // Top-right
            canvas.drawLine(r - cornerLen, t, r, t, cornerPaint)
            canvas.drawLine(r, t, r, t + cornerLen, cornerPaint)
            // Bottom-left
            canvas.drawLine(l, b - cornerLen, l, b, cornerPaint)
            canvas.drawLine(l, b, l + cornerLen, b, cornerPaint)
            // Bottom-right
            canvas.drawLine(r - cornerLen, b, r, b, cornerPaint)
            canvas.drawLine(r, b - cornerLen, r, b, cornerPaint)
        }

        val label = box.label
        if (label.isNotEmpty()) {
            val padH = 5f * density
            val padV = 2.5f * density
            val tw = tagTextPaint.measureText(label)
            val fm = tagTextPaint.fontMetrics
            val th = fm.descent - fm.ascent
            val tagBottom = if (t - th - padV * 2 >= 0f) t - 2f * density else t + th + padV * 2 + 2f * density
            val tagTop = tagBottom - th - padV * 2
            tempRect.set(l, tagTop, l + tw + padH * 2, tagBottom)
            canvas.drawRoundRect(tempRect, 4f * density, 4f * density, tagBgPaint)
            canvas.drawText(label, tempRect.left + padH, tempRect.top + padV - fm.ascent, tagTextPaint)
        }
    }
}
