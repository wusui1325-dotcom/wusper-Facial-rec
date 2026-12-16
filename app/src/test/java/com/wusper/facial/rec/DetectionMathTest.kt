package com.wusper.facial.rec

import com.wusper.facial.rec.model.BoxTracker
import com.wusper.facial.rec.model.DetectedBox
import com.wusper.facial.rec.model.DetectionMath
import com.wusper.facial.rec.model.LandmarkPoint
import com.wusper.facial.rec.model.SkeletonTracker
import com.wusper.facial.rec.model.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionMathTest {

    @Test
    fun computeCaptureSize_alignsTo16Px() {
        val cap = DetectionMath.computeCaptureSize(1080, 2400, maxEdge = 576)
        assertEquals(576, cap.height)
        assertEquals(0, cap.width % 16)
        assertEquals(0, cap.height % 16)
    }

    @Test
    fun enhanceFaceBox_addsPortraitHeadroomAndProfileMargin() {
        val out = DetectionMath.enhanceFaceBox(100f, 100f, 200f, 200f, 500, 800, yawDeg = 30f)
        assertTrue(out[0] < 92f)
        assertTrue(out[1] < 80f) // crown headroom
        assertTrue(out[2] > 208f)
        assertTrue(out[3] > 204f)
    }

    @Test
    fun poseLandmarksToBox_anatomicallyExpandsHeadAndShoulders() {
        val points = listOf(
            LandmarkPoint(DetectionMath.LANDMARK_NOSE, 150f, 120f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_SHOULDER, 110f, 180f, 0.85f),
            LandmarkPoint(DetectionMath.LANDMARK_RIGHT_SHOULDER, 190f, 180f, 0.85f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_HIP, 120f, 300f, 0.75f),
        )
        val box = DetectionMath.poseLandmarksToBox(points, srcWidth = 400, srcHeight = 600)
        assertNotNull(box)
        assertTrue(box!!.top < 95f) // expanded above nose for crown
        assertTrue(box.left < 95f)
        assertTrue(box.right > 205f)
        assertTrue(box.bottom > 300f)
    }

    @Test
    fun poseLandmarksToBox_returnsNullWhenTooFewVisible() {
        val points = listOf(
            LandmarkPoint(DetectionMath.LANDMARK_NOSE, 100f, 100f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_SHOULDER, 200f, 100f, 0.2f),
        )
        assertNull(DetectionMath.poseLandmarksToBox(points, srcWidth = 400, srcHeight = 600))
    }

    @Test
    fun extractMaskPersonBoxes_findsMultipleSeparatePeople() {
        val w = 64
        val h = 64
        val mask = FloatArray(w * h)
        // Person 1 on left (x: 4..18, y: 10..50)
        for (y in 10..50) {
            for (x in 4..18) {
                mask[y * w + x] = 0.95f
            }
        }
        // Person 2 on right (x: 40..58, y: 12..54)
        for (y in 12..54) {
            for (x in 40..58) {
                mask[y * w + x] = 0.90f
            }
        }
        val boxes = DetectionMath.extractMaskPersonBoxes(mask, w, h, gridMaxDim = 64)
        assertEquals(2, boxes.size)
    }

    @Test
    fun boxTracker_smoothsAndHoldsBrieflyWithoutFlicker() {
        val tracker = BoxTracker(smoothAlpha = 0.5f, holdDurationMs = 150L)
        val b1 = DetectedBox(100f, 100f, 200f, 200f, TargetKind.FACE, "人像", 1f, trackingId = 7)
        val b2 = DetectedBox(120f, 100f, 220f, 200f, TargetKind.FACE, "人像", 1f, trackingId = 7)

        val r1 = tracker.update(listOf(b1), nowMs = 1000L)
        assertEquals(100f, r1[0].left, 0.1f)

        val r2 = tracker.update(listOf(b2), nowMs = 1050L)
        assertEquals(110f, r2[0].left, 0.1f) // EMA smoothed halfway

        // Temporarily missed at +100ms -> still held
        val r3 = tracker.update(emptyList(), nowMs = 1150L)
        assertEquals(1, r3.size)

        // Expired after holdDurationMs -> cleared
        val r4 = tracker.update(emptyList(), nowMs = 1300L)
        assertEquals(0, r4.size)
    }

    @Test
    fun computeFingerprintDiff_distinguishesStaticAndMovingFrames() {
        val a = IntArray(144) { 100 }
        val b = IntArray(144) { 101 }
        val c = IntArray(144) { 140 }
        assertTrue(DetectionMath.computeFingerprintDiff(a, b) < 2.2f)
        assertTrue(DetectionMath.computeFingerprintDiff(a, c) > 20f)
    }

    @Test
    fun buildScreenSkeleton_mapsJointsAndHeadCircle() {
        val points = listOf(
            LandmarkPoint(DetectionMath.LANDMARK_NOSE, 200f, 100f, 0.95f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_SHOULDER, 160f, 160f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_RIGHT_SHOULDER, 240f, 160f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_HIP, 170f, 280f, 0.85f),
            LandmarkPoint(DetectionMath.LANDMARK_RIGHT_HIP, 230f, 280f, 0.85f),
        )
        val skel = DetectionMath.buildScreenSkeleton(points, 400, 600, 800, 1200)
        assertNotNull(skel)
        assertEquals(400f, skel!!.headCenterX!!, 0.5f)
        assertEquals(200f, skel.headCenterY!!, 0.5f)
        assertTrue(skel.headRadius!! > 20f)
        assertEquals(320f, skel.joints[DetectionMath.LANDMARK_LEFT_SHOULDER]!!.x, 0.5f)
    }

    @Test
    fun skeletonTracker_smoothsAndExpiresCleanly() {
        val tracker = SkeletonTracker(smoothAlpha = 0.5f, holdDurationMs = 150L)
        val pts1 = listOf(
            LandmarkPoint(DetectionMath.LANDMARK_NOSE, 100f, 100f, 0.95f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_SHOULDER, 80f, 160f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_RIGHT_SHOULDER, 120f, 160f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_HIP, 90f, 260f, 0.9f),
        )
        val pts2 = listOf(
            LandmarkPoint(DetectionMath.LANDMARK_NOSE, 120f, 100f, 0.95f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_SHOULDER, 100f, 160f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_RIGHT_SHOULDER, 140f, 160f, 0.9f),
            LandmarkPoint(DetectionMath.LANDMARK_LEFT_HIP, 110f, 260f, 0.9f),
        )
        val s1 = DetectionMath.buildScreenSkeleton(pts1, 400, 600, 400, 600)
        val s2 = DetectionMath.buildScreenSkeleton(pts2, 400, 600, 400, 600)

        val r1 = tracker.update(s1, 1000L)
        assertEquals(100f, r1!!.headCenterX!!, 0.1f)

        val r2 = tracker.update(s2, 1050L)
        assertEquals(110f, r2!!.headCenterX!!, 0.1f)

        assertNotNull(tracker.update(null, 1150L))
        assertNull(tracker.update(null, 1300L))
    }
}
