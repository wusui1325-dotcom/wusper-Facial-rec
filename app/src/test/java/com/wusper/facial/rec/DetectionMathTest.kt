package com.wusper.facial.rec

import com.wusper.facial.rec.model.DetectionMath
import com.wusper.facial.rec.model.LandmarkPoint
import com.wusper.facial.rec.model.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionMathTest {

    @Test
    fun computeCaptureSize_scalesAndReturnsEvenDimensions() {
        val cap = DetectionMath.computeCaptureSize(1080, 2400, maxEdge = 640)
        assertEquals(640, cap.height)
        assertEquals(0, cap.width % 2)
        assertEquals(0, cap.height % 2)
        assertTrue(cap.width in 280..296)
    }

    @Test
    fun scaleBoxToScreen_mapsCoordinatesAccurately() {
        val box = DetectionMath.scaleBoxToScreen(
            left = 100f,
            top = 200f,
            right = 200f,
            bottom = 400f,
            srcWidth = 400,
            srcHeight = 800,
            dstWidth = 1080,
            dstHeight = 2160,
            kind = TargetKind.FACE,
            label = "人臉",
        )
        assertEquals(270f, box.left, 0.5f)
        assertEquals(540f, box.top, 0.5f)
        assertEquals(540f, box.right, 0.5f)
        assertEquals(1080f, box.bottom, 0.5f)
    }

    @Test
    fun poseLandmarksToBox_buildsPaddedBoxForVisibleLandmarks() {
        val points = listOf(
            LandmarkPoint(100f, 100f, 0.9f),
            LandmarkPoint(200f, 100f, 0.85f),
            LandmarkPoint(120f, 300f, 0.8f),
            LandmarkPoint(180f, 300f, 0.75f),
        )
        val box = DetectionMath.poseLandmarksToBox(points, srcWidth = 400, srcHeight = 600)
        assertNotNull(box)
        assertTrue(box!!.left < 100f)
        assertTrue(box.right > 200f)
        assertTrue(box.top < 100f)
        assertTrue(box.bottom > 300f)
    }

    @Test
    fun poseLandmarksToBox_returnsNullWhenTooFewVisible() {
        val points = listOf(
            LandmarkPoint(100f, 100f, 0.9f),
            LandmarkPoint(200f, 100f, 0.2f),
            LandmarkPoint(120f, 300f, 0.1f),
        )
        assertNull(DetectionMath.poseLandmarksToBox(points, srcWidth = 400, srcHeight = 600))
    }
}
