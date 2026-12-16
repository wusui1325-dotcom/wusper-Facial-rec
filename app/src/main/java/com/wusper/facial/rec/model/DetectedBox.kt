package com.wusper.facial.rec.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class TargetKind {
    FACE,
    PERSON,
}

data class DetectedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val kind: TargetKind,
    val label: String = "",
)

data class CaptureSize(
    val width: Int,
    val height: Int,
)

data class LandmarkPoint(
    val x: Float,
    val y: Float,
    val likelihood: Float,
)

object DetectionMath {
    fun computeCaptureSize(screenWidth: Int, screenHeight: Int, maxEdge: Int = 640): CaptureSize {
        val safeW = max(16, screenWidth)
        val safeH = max(16, screenHeight)
        val longest = max(safeW, safeH)
        val scale = if (longest > maxEdge) maxEdge.toFloat() / longest.toFloat() else 1f
        val rawW = (safeW * scale).roundToInt()
        val rawH = (safeH * scale).roundToInt()
        val evenW = max(16, rawW and 1.inv())
        val evenH = max(16, rawH and 1.inv())
        return CaptureSize(evenW, evenH)
    }

    fun scaleBoxToScreen(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        srcWidth: Int,
        srcHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
        kind: TargetKind,
        label: String = "",
    ): DetectedBox {
        val sx = dstWidth.toFloat() / max(1, srcWidth).toFloat()
        val sy = dstHeight.toFloat() / max(1, srcHeight).toFloat()
        val l = (left * sx).coerceIn(0f, dstWidth.toFloat())
        val t = (top * sy).coerceIn(0f, dstHeight.toFloat())
        val r = (right * sx).coerceIn(0f, dstWidth.toFloat())
        val b = (bottom * sy).coerceIn(0f, dstHeight.toFloat())
        return DetectedBox(
            left = min(l, r),
            top = min(t, b),
            right = max(l, r),
            bottom = max(t, b),
            kind = kind,
            label = label,
        )
    }

    fun poseLandmarksToBox(
        points: List<LandmarkPoint>,
        srcWidth: Int,
        srcHeight: Int,
        minLikelihood: Float = 0.45f,
        minVisiblePoints: Int = 4,
        paddingRatio: Float = 0.08f,
    ): DetectedBox? {
        val visible = points.filter {
            it.likelihood >= minLikelihood &&
                it.x in -srcWidth * 0.1f..srcWidth * 1.1f &&
                it.y in -srcHeight * 0.1f..srcHeight * 1.1f
        }
        if (visible.size < minVisiblePoints) return null

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var maxY = Float.MIN_VALUE
        for (p in visible) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
        }

        val w = maxX - minX
        val h = maxY - minY
        if (w < 12f || h < 12f) return null

        val padX = max(8f, w * paddingRatio)
        val padY = max(8f, h * paddingRatio)

        return DetectedBox(
            left = (minX - padX).coerceIn(0f, srcWidth.toFloat()),
            top = (minY - padY).coerceIn(0f, srcHeight.toFloat()),
            right = (maxX + padX).coerceIn(0f, srcWidth.toFloat()),
            bottom = (maxY + padY).coerceIn(0f, srcHeight.toFloat()),
            kind = TargetKind.PERSON,
            label = "人形",
        )
    }
}
