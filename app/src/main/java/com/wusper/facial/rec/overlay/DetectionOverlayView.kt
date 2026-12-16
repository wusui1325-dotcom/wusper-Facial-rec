package com.wusper.facial.rec.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.wusper.facial.rec.model.DetectedBox
import com.wusper.facial.rec.model.DetectedSkeleton
import com.wusper.facial.rec.model.DetectionMath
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

    // Stick-figure skeleton paints (dark halo + bright neon yellow core for visibility on any webpage)
    private val boneHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(165, 10, 14, 20)
    }

    private val boneCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.parseColor("#FFD600")
    }

    private val jointOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FF6D00")
    }

    private val jointInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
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
        if (!scanning || paused) return

        val boxes = ScannerState.detectedBoxes.value
        val skeleton = if (ScannerState.drawSkeleton.value) ScannerState.detectedSkeleton.value else null

        getLocationOnScreen(screenLoc)
        val offsetX = screenLoc[0].toFloat()
        val offsetY = screenLoc[1].toFloat()

        for (box in boxes) {
            drawBox(canvas, box, offsetX, offsetY)
        }

        if (skeleton != null) {
            drawStickFigure(canvas, skeleton, offsetX, offsetY)
        }

        if (ScannerState.showHud.value) {
            val modeTag = if (ScannerState.isIdleSaving.value) "省電" else "${ScannerState.lastLatencyMs.value}ms"
            val text = "目標 ${boxes.size} · $modeTag"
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

    private fun drawStickFigure(
        canvas: Canvas,
        skeleton: DetectedSkeleton,
        offsetX: Float,
        offsetY: Float,
    ) {
        val joints = skeleton.joints
        val lSh = joints[DetectionMath.LANDMARK_LEFT_SHOULDER]
        val rSh = joints[DetectionMath.LANDMARK_RIGHT_SHOULDER]
        val lHip = joints[DetectionMath.LANDMARK_LEFT_HIP]
        val rHip = joints[DetectionMath.LANDMARK_RIGHT_HIP]

        val midShX = if (lSh != null && rSh != null) (lSh.x + rSh.x) * 0.5f else null
        val midShY = if (lSh != null && rSh != null) (lSh.y + rSh.y) * 0.5f else null
        val midHipX = if (lHip != null && rHip != null) (lHip.x + rHip.x) * 0.5f else null
        val midHipY = if (lHip != null && rHip != null) (lHip.y + rHip.y) * 0.5f else null

        // Helper to draw a bone segment with dark halo + bright core
        fun drawBone(x1: Float, y1: Float, x2: Float, y2: Float) {
            val sx1 = x1 - offsetX
            val sy1 = y1 - offsetY
            val sx2 = x2 - offsetX
            val sy2 = y2 - offsetY
            canvas.drawLine(sx1, sy1, sx2, sy2, boneHaloPaint)
            canvas.drawLine(sx1, sy1, sx2, sy2, boneCorePaint)
        }

        // 1. Spine (mid-shoulder to mid-hip) for crisp stick-figure body
        if (midShX != null && midShY != null && midHipX != null && midHipY != null) {
            drawBone(midShX, midShY, midHipX, midHipY)
        } else {
            // Fallback side torso lines if one side is occluded
            if (lSh != null && lHip != null) drawBone(lSh.x, lSh.y, lHip.x, lHip.y)
            if (rSh != null && rHip != null) drawBone(rSh.x, rSh.y, rHip.x, rHip.y)
        }

        // 2. Neck (head bottom to mid-shoulder)
        val hx = skeleton.headCenterX
        val hy = skeleton.headCenterY
        val hr = skeleton.headRadius
        if (hx != null && hy != null && hr != null && midShX != null && midShY != null) {
            drawBone(hx, hy + hr, midShX, midShY)
        }

        // 3. Shoulders, hips, arms, and legs
        for ((aType, bType) in DetectionMath.SKELETON_BONES) {
            val a = joints[aType] ?: continue
            val b = joints[bType] ?: continue
            drawBone(a.x, a.y, b.x, b.y)
        }

        // 4. Stick-figure head circle
        if (hx != null && hy != null && hr != null) {
            val cx = hx - offsetX
            val cy = hy - offsetY
            canvas.drawCircle(cx, cy, hr, boneHaloPaint)
            canvas.drawCircle(cx, cy, hr, boneCorePaint)
        }

        // 5. Crisp joint dots
        val outerR = 4.2f * density
        val innerR = 2.0f * density
        for (type in DetectionMath.SKELETON_JOINT_TYPES) {
            val j = joints[type] ?: continue
            val jx = j.x - offsetX
            val jy = j.y - offsetY
            canvas.drawCircle(jx, jy, outerR, jointOuterPaint)
            canvas.drawCircle(jx, jy, innerR, jointInnerPaint)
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

        val cornerLen = min(18f * density, min(r - l, b - t) * 0.25f)
        if (cornerLen >= 4f * density) {
            canvas.drawLine(l, t + cornerLen, l, t, cornerPaint)
            canvas.drawLine(l, t, l + cornerLen, t, cornerPaint)
            canvas.drawLine(r - cornerLen, t, r, t, cornerPaint)
            canvas.drawLine(r, t, r, t + cornerLen, cornerPaint)
            canvas.drawLine(l, b - cornerLen, l, b, cornerPaint)
            canvas.drawLine(l, b, l + cornerLen, b, cornerPaint)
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
