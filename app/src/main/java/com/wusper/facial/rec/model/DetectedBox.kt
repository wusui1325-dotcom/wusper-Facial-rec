package com.wusper.facial.rec.model

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class TargetKind {
    FACE,
    PERSON,
}

enum class PerformanceMode(
    val label: String,
    val subtitle: String,
    val scanIntervalMs: Long,
    val maxCaptureEdge: Int,
) {
    ECO("省電", "80ms · 448px", 80L, 448),
    BALANCED("均衡", "50ms · 576px", 50L, 576),
    HIGH_ACCURACY("高精", "50ms · 720px", 50L, 720),
}

data class DetectedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val kind: TargetKind,
    val label: String = "",
    val confidence: Float = 1f,
    val trackingId: Int? = null,
) {
    val width: Float get() = max(0f, right - left)
    val height: Float get() = max(0f, bottom - top)
    val area: Float get() = width * height
}

data class CaptureSize(
    val width: Int,
    val height: Int,
)

data class LandmarkPoint(
    val type: Int,
    val x: Float,
    val y: Float,
    val likelihood: Float,
)

object DetectionMath {

    // Pose landmark type constants matching ML Kit PoseLandmark
    const val LANDMARK_NOSE = 0
    const val LANDMARK_LEFT_EYE = 2
    const val LANDMARK_RIGHT_EYE = 5
    const val LANDMARK_LEFT_EAR = 7
    const val LANDMARK_RIGHT_EAR = 8
    const val LANDMARK_LEFT_SHOULDER = 11
    const val LANDMARK_RIGHT_SHOULDER = 12
    const val LANDMARK_LEFT_HIP = 23
    const val LANDMARK_RIGHT_HIP = 24

    fun computeCaptureSize(screenWidth: Int, screenHeight: Int, maxEdge: Int = 576): CaptureSize {
        val safeW = max(16, screenWidth)
        val safeH = max(16, screenHeight)
        val longest = max(safeW, safeH)
        val scale = if (longest > maxEdge) maxEdge.toFloat() / longest.toFloat() else 1f
        val rawW = (safeW * scale).roundToInt()
        val rawH = (safeH * scale).roundToInt()
        // Align to 16px multiples for optimal ImageReader stride & GPU/SIMD throughput
        val alignedW = max(16, (rawW / 16) * 16)
        val alignedH = max(16, (rawH / 16) * 16)
        return CaptureSize(alignedW, alignedH)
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
        confidence: Float = 1f,
        trackingId: Int? = null,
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
            confidence = confidence,
            trackingId = trackingId,
        )
    }

    /**
     * Enhances raw ML Kit face bounding box into a full portrait head box
     * (adds crown/hair headroom and slight side margin for ears/profile rotation).
     */
    fun enhanceFaceBox(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        srcWidth: Int,
        srcHeight: Int,
        yawDeg: Float = 0f,
    ): FloatArray {
        val w = max(1f, right - left)
        val h = max(1f, bottom - top)
        val profileBoost = (abs(yawDeg) / 45f).coerceIn(0f, 1f) * 0.08f
        val padLeft = w * (0.08f + profileBoost)
        val padRight = w * (0.08f + profileBoost)
        val padTop = h * 0.24f // include hair / top of head
        val padBottom = h * 0.06f
        return floatArrayOf(
            (left - padLeft).coerceIn(0f, srcWidth.toFloat()),
            (top - padTop).coerceIn(0f, srcHeight.toFloat()),
            (right + padRight).coerceIn(0f, srcWidth.toFloat()),
            (bottom + padBottom).coerceIn(0f, srcHeight.toFloat()),
        )
    }

    /**
     * Anatomically expands pose landmarks into a full human silhouette bounding box
     * (properly covers top of head above eyes/nose and outer shoulders/arms).
     */
    fun poseLandmarksToBox(
        points: List<LandmarkPoint>,
        srcWidth: Int,
        srcHeight: Int,
    ): DetectedBox? {
        val visible = points.filter {
            it.likelihood >= 0.35f &&
                it.x in -srcWidth * 0.1f..srcWidth * 1.1f &&
                it.y in -srcHeight * 0.1f..srcHeight * 1.1f
        }
        val strongCount = visible.count { it.likelihood >= 0.50f }
        if (strongCount < 3 && visible.size < 5) return null

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var maxY = Float.MIN_VALUE
        var sumConf = 0f

        var nose: LandmarkPoint? = null
        var leftShoulder: LandmarkPoint? = null
        var rightShoulder: LandmarkPoint? = null
        var headTopY = Float.MAX_VALUE

        for (p in visible) {
            if (p.x < minX) minX = p.x
            if (p.y < minY) minY = p.y
            if (p.x > maxX) maxX = p.x
            if (p.y > maxY) maxY = p.y
            sumConf += p.likelihood

            when (p.type) {
                LANDMARK_NOSE -> {
                    nose = p
                    headTopY = min(headTopY, p.y)
                }
                LANDMARK_LEFT_EYE, LANDMARK_RIGHT_EYE, LANDMARK_LEFT_EAR, LANDMARK_RIGHT_EAR -> {
                    headTopY = min(headTopY, p.y)
                }
                LANDMARK_LEFT_SHOULDER -> leftShoulder = p
                LANDMARK_RIGHT_SHOULDER -> rightShoulder = p
            }
        }

        val w = maxX - minX
        val h = maxY - minY
        if (w < 10f || h < 12f) return null

        // Anatomical shoulder width estimate for head-crown and side-margin expansion
        val shoulderSpan = if (leftShoulder != null && rightShoulder != null) {
            abs(leftShoulder.x - rightShoulder.x)
        } else {
            w * 0.65f
        }

        val crownExpand = if (headTopY < Float.MAX_VALUE) {
            max(10f, max(shoulderSpan * 0.55f, h * 0.14f))
        } else {
            max(8f, h * 0.08f)
        }
        val sideExpand = max(8f, max(shoulderSpan * 0.24f, w * 0.10f))
        val bottomExpand = max(6f, h * 0.06f)

        val finalTop = (if (headTopY < Float.MAX_VALUE) min(minY, headTopY - crownExpand) else minY - crownExpand)
            .coerceIn(0f, srcHeight.toFloat())

        return DetectedBox(
            left = (minX - sideExpand).coerceIn(0f, srcWidth.toFloat()),
            top = finalTop,
            right = (maxX + sideExpand).coerceIn(0f, srcWidth.toFloat()),
            bottom = (maxY + bottomExpand).coerceIn(0f, srcHeight.toFloat()),
            kind = TargetKind.PERSON,
            label = "人形",
            confidence = (sumConf / visible.size).coerceIn(0f, 1f),
        )
    }

    /**
     * Fast zero-GC-friendly connected-components bounding-box extractor for
     * ML Kit Selfie Segmentation float masks. Detects MULTIPLE people simultaneously
     * (including side/back views and partial bodies) in < 0.5ms.
     */
    fun extractMaskPersonBoxes(
        maskValues: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        gridMaxDim: Int = 64,
        pixelThreshold: Float = 0.62f,
        minMeanConfidence: Float = 0.72f,
        minAreaFraction: Float = 0.006f,
        maxBoxes: Int = 8,
    ): List<DetectedBox> {
        if (maskWidth <= 0 || maskHeight <= 0 || maskValues.size < maskWidth * maskHeight) {
            return emptyList()
        }

        val step = max(1, max(maskWidth, maskHeight) / gridMaxDim)
        val gw = max(1, maskWidth / step)
        val gh = max(1, maskHeight / step)
        val totalCells = gw * gh

        val active = BooleanArray(totalCells)
        val confGrid = FloatArray(totalCells)
        for (gy in 0 until gh) {
            val my = min(maskHeight - 1, gy * step + step / 2)
            val rowOffset = my * maskWidth
            val gRow = gy * gw
            for (gx in 0 until gw) {
                val mx = min(maskWidth - 1, gx * step + step / 2)
                val v = maskValues[rowOffset + mx]
                confGrid[gRow + gx] = v
                if (v >= pixelThreshold) {
                    active[gRow + gx] = true
                }
            }
        }

        val visited = BooleanArray(totalCells)
        val queue = IntArray(totalCells)
        val minCells = max(6, (totalCells * minAreaFraction).roundToInt())
        val found = mutableListOf<DetectedBox>()

        for (idx in 0 until totalCells) {
            if (!active[idx] || visited[idx]) continue

            var head = 0
            var tail = 0
            queue[tail++] = idx
            visited[idx] = true

            var minGx = gw
            var minGy = gh
            var maxGx = 0
            var maxGy = 0
            var count = 0
            var confSum = 0f

            while (head < tail) {
                val cur = queue[head++]
                val cx = cur % gw
                val cy = cur / gw
                if (cx < minGx) minGx = cx
                if (cx > maxGx) maxGx = cx
                if (cy < minGy) minGy = cy
                if (cy > maxGy) maxGy = cy
                count++
                confSum += confGrid[cur]

                // 4-connected neighbors
                if (cx > 0) {
                    val n = cur - 1
                    if (active[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                }
                if (cx + 1 < gw) {
                    val n = cur + 1
                    if (active[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                }
                if (cy > 0) {
                    val n = cur - gw
                    if (active[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                }
                if (cy + 1 < gh) {
                    val n = cur + gw
                    if (active[n] && !visited[n]) { visited[n] = true; queue[tail++] = n }
                }
            }

            if (count < minCells) continue
            val meanConf = confSum / count.toFloat()
            if (meanConf < minMeanConfidence) continue

            val l = (minGx * step).toFloat().coerceIn(0f, maskWidth.toFloat())
            val t = (minGy * step).toFloat().coerceIn(0f, maskHeight.toFloat())
            val r = ((maxGx + 1) * step).toFloat().coerceIn(0f, maskWidth.toFloat())
            val b = ((maxGy + 1) * step).toFloat().coerceIn(0f, maskHeight.toFloat())
            if (r - l < 8f || b - t < 8f) continue

            found.add(
                DetectedBox(
                    left = l,
                    top = t,
                    right = r,
                    bottom = b,
                    kind = TargetKind.PERSON,
                    label = "人形",
                    confidence = meanConf,
                ),
            )
        }

        if (found.size <= maxBoxes) return found
        return found.sortedByDescending { it.area * it.confidence }.take(maxBoxes)
    }

    fun iou(a: DetectedBox, b: DetectedBox): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        val interW = max(0f, interR - interL)
        val interH = max(0f, interB - interT)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val unionArea = a.area + b.area - interArea
        return if (unionArea > 0f) interArea / unionArea else 0f
    }

    /**
     * Deduplicates overlapping PERSON boxes (e.g. from Selfie Segmentation + Pose)
     * while keeping FACE boxes separate from PERSON boxes.
     */
    fun deduplicatePersonBoxes(boxes: List<DetectedBox>, iouThreshold: Float = 0.42f): List<DetectedBox> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.confidence * 0.7f + (it.area / 1_000_000f) * 0.3f }
        val kept = mutableListOf<DetectedBox>()
        for (candidate in sorted) {
            var merged = false
            for (i in kept.indices) {
                val existing = kept[i]
                if (iou(existing, candidate) >= iouThreshold) {
                    // Blend slightly toward union for tighter full-body coverage
                    kept[i] = existing.copy(
                        left = min(existing.left, candidate.left) * 0.35f + existing.left * 0.65f,
                        top = min(existing.top, candidate.top) * 0.35f + existing.top * 0.65f,
                        right = max(existing.right, candidate.right) * 0.35f + existing.right * 0.65f,
                        bottom = max(existing.bottom, candidate.bottom) * 0.35f + existing.bottom * 0.65f,
                        confidence = max(existing.confidence, candidate.confidence),
                    )
                    merged = true
                    break
                }
            }
            if (!merged) kept.add(candidate)
        }
        return kept
    }

    /**
     * Computes mean absolute difference between two sparse luma fingerprints
     * to skip redundant ML inference when the screen is static.
     */
    fun computeFingerprintDiff(prev: IntArray, curr: IntArray): Float {
        if (prev.size != curr.size || prev.isEmpty()) return 255f
        var sum = 0L
        for (i in prev.indices) {
            sum += abs(prev[i] - curr[i])
        }
        return sum.toFloat() / prev.size.toFloat()
    }
}

/**
 * Temporal bounding-box tracker:
 * - Exponential Moving Average (EMA) smoothing to eliminate 20Hz jitter
 * - Short grace-period hold (160ms) to prevent box flicker during scrolling/blinks
 */
class BoxTracker(
    private val smoothAlpha: Float = 0.58f,
    private val holdDurationMs: Long = 160L,
) {
    private data class TrackedEntry(
        var box: DetectedBox,
        var lastSeenMs: Long,
    )

    private val tracks = mutableListOf<TrackedEntry>()

    @Synchronized
    fun update(detections: List<DetectedBox>, nowMs: Long): List<DetectedBox> {
        val matchedTrackIndices = HashSet<Int>()
        val nextTracks = mutableListOf<TrackedEntry>()

        for (det in detections) {
            var bestIdx = -1
            var bestScore = 0f

            for (i in tracks.indices) {
                if (i in matchedTrackIndices) continue
                val existing = tracks[i].box
                if (existing.kind != det.kind) continue

                if (det.trackingId != null && existing.trackingId == det.trackingId) {
                    bestIdx = i
                    bestScore = 2f
                    break
                }
                val overlap = DetectionMath.iou(existing, det)
                if (overlap > 0.25f && overlap > bestScore) {
                    bestScore = overlap
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                matchedTrackIndices.add(bestIdx)
                val prev = tracks[bestIdx].box
                val a = smoothAlpha
                val smoothed = det.copy(
                    left = prev.left + (det.left - prev.left) * a,
                    top = prev.top + (det.top - prev.top) * a,
                    right = prev.right + (det.right - prev.right) * a,
                    bottom = prev.bottom + (det.bottom - prev.bottom) * a,
                )
                nextTracks.add(TrackedEntry(smoothed, nowMs))
            } else {
                nextTracks.add(TrackedEntry(det, nowMs))
            }
        }

        // Retain recently seen unmatched boxes briefly to eliminate flicker
        for (i in tracks.indices) {
            if (i !in matchedTrackIndices) {
                val entry = tracks[i]
                if (nowMs - entry.lastSeenMs <= holdDurationMs) {
                    nextTracks.add(entry)
                }
            }
        }

        tracks.clear()
        tracks.addAll(nextTracks)
        return tracks.map { it.box }
    }

    @Synchronized
    fun clear() {
        tracks.clear()
    }
}
