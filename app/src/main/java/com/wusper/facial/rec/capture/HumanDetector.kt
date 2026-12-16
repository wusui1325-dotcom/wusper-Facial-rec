package com.wusper.facial.rec.capture

import android.graphics.Bitmap
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.wusper.facial.rec.model.DetectedBox
import com.wusper.facial.rec.model.DetectionMath
import com.wusper.facial.rec.model.LandmarkPoint
import com.wusper.facial.rec.model.TargetKind

class HumanDetector {

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f)
            .enableTracking()
            .build(),
    )

    private val poseDetector = PoseDetection.getClient(
        PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .build(),
    )

    fun detect(
        bitmap: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        detectFaces: Boolean,
        detectBodies: Boolean,
        onComplete: (List<DetectedBox>) -> Unit,
    ) {
        if (!detectFaces && !detectBodies) {
            onComplete(emptyList())
            return
        }

        val srcW = bitmap.width
        val srcH = bitmap.height
        val inputImage = InputImage.fromBitmap(bitmap, 0)

        val faceTask: Task<List<Face>>? = if (detectFaces) faceDetector.process(inputImage) else null
        val poseTask: Task<Pose>? = if (detectBodies) poseDetector.process(inputImage) else null

        val tasks = mutableListOf<Task<*>>()
        if (faceTask != null) tasks.add(faceTask)
        if (poseTask != null) tasks.add(poseTask)

        Tasks.whenAllComplete(tasks).addOnCompleteListener {
            val results = mutableListOf<DetectedBox>()

            if (faceTask != null && faceTask.isSuccessful) {
                val faces = faceTask.result ?: emptyList()
                for (face in faces) {
                    val b = face.boundingBox
                    results.add(
                        DetectionMath.scaleBoxToScreen(
                            left = b.left.toFloat(),
                            top = b.top.toFloat(),
                            right = b.right.toFloat(),
                            bottom = b.bottom.toFloat(),
                            srcWidth = srcW,
                            srcHeight = srcH,
                            dstWidth = screenWidth,
                            dstHeight = screenHeight,
                            kind = TargetKind.FACE,
                            label = "人臉",
                        ),
                    )
                }
            }

            if (poseTask != null && poseTask.isSuccessful) {
                val pose = poseTask.result
                if (pose != null) {
                    val landmarks = pose.allPoseLandmarks.map { lm ->
                        LandmarkPoint(
                            x = lm.position.x,
                            y = lm.position.y,
                            likelihood = lm.inFrameLikelihood,
                        )
                    }
                    val personBox = DetectionMath.poseLandmarksToBox(
                        points = landmarks,
                        srcWidth = srcW,
                        srcHeight = srcH,
                    )
                    if (personBox != null) {
                        results.add(
                            DetectionMath.scaleBoxToScreen(
                                left = personBox.left,
                                top = personBox.top,
                                right = personBox.right,
                                bottom = personBox.bottom,
                                srcWidth = srcW,
                                srcHeight = srcH,
                                dstWidth = screenWidth,
                                dstHeight = screenHeight,
                                kind = TargetKind.PERSON,
                                label = "人形",
                            ),
                        )
                    }
                }
            }

            onComplete(results)
        }
    }

    fun close() {
        try {
            faceDetector.close()
        } catch (_: Exception) {
        }
        try {
            poseDetector.close()
        } catch (_: Exception) {
        }
    }
}
