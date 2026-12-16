package com.wusper.facial.rec.capture

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.defaults.PoseDetectorOptions
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.SegmentationMask
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.wusper.facial.rec.model.BoxTracker
import com.wusper.facial.rec.model.DetectedBox
import com.wusper.facial.rec.model.DetectedSkeleton
import com.wusper.facial.rec.model.DetectionMath
import com.wusper.facial.rec.model.LandmarkPoint
import com.wusper.facial.rec.model.SkeletonTracker
import com.wusper.facial.rec.model.TargetKind
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class HumanDetector {

    private val mlExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "WusperMLWorker").apply {
            priority = Thread.NORM_PRIORITY + 1
        }
    }

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.035f)
            .enableTracking()
            .setExecutor(mlExecutor)
            .build(),
    )

    private val selfieSegmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.STREAM_MODE)
            .setExecutor(mlExecutor)
            .build(),
    )

    private val poseDetector = PoseDetection.getClient(
        PoseDetectorOptions.Builder()
            .setDetectorMode(PoseDetectorOptions.STREAM_MODE)
            .setExecutor(mlExecutor)
            .build(),
    )

    private val boxTracker = BoxTracker(smoothAlpha = 0.58f, holdDurationMs = 160L)
    private val skeletonTracker = SkeletonTracker(smoothAlpha = 0.62f, holdDurationMs = 160L)
    private var reusableMaskFloats = FloatArray(0)
    private var frameCounter = 0L

    fun resetTracking() {
        boxTracker.clear()
        skeletonTracker.clear()
        frameCounter = 0L
    }

    fun detect(
        bitmap: Bitmap,
        screenWidth: Int,
        screenHeight: Int,
        detectFaces: Boolean,
        detectBodies: Boolean,
        drawSkeleton: Boolean,
        onComplete: (List<DetectedBox>, DetectedSkeleton?) -> Unit,
    ) {
        if (!detectFaces && !detectBodies && !drawSkeleton) {
            boxTracker.clear()
            skeletonTracker.clear()
            onComplete(emptyList(), null)
            return
        }

        val srcW = bitmap.width
        val srcH = bitmap.height
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val tick = frameCounter++

        val faceTask: Task<List<Face>>? = if (detectFaces) {
            faceDetector.process(inputImage)
        } else {
            null
        }

        val segTask: Task<SegmentationMask>? = if (detectBodies) {
            selfieSegmenter.process(inputImage)
        } else {
            null
        }

        // Run Pose on every active frame when stick-figure skeleton is enabled for silky 20 FPS animation;
        // otherwise interleave every 2nd active frame to save power.
        val runPose = drawSkeleton || (detectBodies && (tick % 2L == 0L))
        val poseTask: Task<Pose>? = if (runPose) {
            poseDetector.process(inputImage)
        } else {
            null
        }

        val tasks = ArrayList<Task<*>>(3)
        if (faceTask != null) tasks.add(faceTask)
        if (segTask != null) tasks.add(segTask)
        if (poseTask != null) tasks.add(poseTask)

        Tasks.whenAllComplete(tasks).addOnCompleteListener(mlExecutor) {
            val faceBoxes = ArrayList<DetectedBox>()
            val rawPersonBoxes = ArrayList<DetectedBox>()
            var rawSkeleton: DetectedSkeleton? = null

            if (faceTask != null && faceTask.isSuccessful) {
                val faces = faceTask.result ?: emptyList()
                for (face in faces) {
                    val b = face.boundingBox
                    val enhanced = DetectionMath.enhanceFaceBox(
                        left = b.left.toFloat(),
                        top = b.top.toFloat(),
                        right = b.right.toFloat(),
                        bottom = b.bottom.toFloat(),
                        srcWidth = srcW,
                        srcHeight = srcH,
                        yawDeg = face.headEulerAngleY,
                    )
                    faceBoxes.add(
                        DetectionMath.scaleBoxToScreen(
                            left = enhanced[0],
                            top = enhanced[1],
                            right = enhanced[2],
                            bottom = enhanced[3],
                            srcWidth = srcW,
                            srcHeight = srcH,
                            dstWidth = screenWidth,
                            dstHeight = screenHeight,
                            kind = TargetKind.FACE,
                            label = "人像",
                            confidence = 1f,
                            trackingId = face.trackingId,
                        ),
                    )
                }
            }

            if (segTask != null && segTask.isSuccessful) {
                val mask = segTask.result
                if (mask != null) {
                    val mw = mask.width
                    val mh = mask.height
                    val total = mw * mh
                    if (total > 0) {
                        if (reusableMaskFloats.size < total) {
                            reusableMaskFloats = FloatArray(total)
                        }
                        val buf = mask.buffer
                        buf.rewind()
                        buf.asFloatBuffer().get(reusableMaskFloats, 0, total)

                        val maskBoxes = DetectionMath.extractMaskPersonBoxes(
                            maskValues = reusableMaskFloats,
                            maskWidth = mw,
                            maskHeight = mh,
                        )
                        for (mb in maskBoxes) {
                            rawPersonBoxes.add(
                                DetectionMath.scaleBoxToScreen(
                                    left = mb.left,
                                    top = mb.top,
                                    right = mb.right,
                                    bottom = mb.bottom,
                                    srcWidth = mw,
                                    srcHeight = mh,
                                    dstWidth = screenWidth,
                                    dstHeight = screenHeight,
                                    kind = TargetKind.PERSON,
                                    label = "人形",
                                    confidence = mb.confidence,
                                ),
                            )
                        }
                    }
                }
            }

            if (poseTask != null && poseTask.isSuccessful) {
                val pose = poseTask.result
                if (pose != null) {
                    val landmarks = pose.allPoseLandmarks.map { lm ->
                        LandmarkPoint(
                            type = lm.landmarkType,
                            x = lm.position.x,
                            y = lm.position.y,
                            likelihood = lm.inFrameLikelihood,
                        )
                    }
                    if (detectBodies) {
                        val personBox = DetectionMath.poseLandmarksToBox(
                            points = landmarks,
                            srcWidth = srcW,
                            srcHeight = srcH,
                        )
                        if (personBox != null) {
                            rawPersonBoxes.add(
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
                                    confidence = personBox.confidence,
                                ),
                            )
                        }
                    }
                    if (drawSkeleton) {
                        rawSkeleton = DetectionMath.buildScreenSkeleton(
                            points = landmarks,
                            srcWidth = srcW,
                            srcHeight = srcH,
                            dstWidth = screenWidth,
                            dstHeight = screenHeight,
                        )
                    }
                }
            }

            val nowMs = SystemClock.elapsedRealtime()
            val mergedPeople = DetectionMath.deduplicatePersonBoxes(rawPersonBoxes)
            val combined = ArrayList<DetectedBox>(faceBoxes.size + mergedPeople.size)
            combined.addAll(mergedPeople)
            combined.addAll(faceBoxes)

            val trackedBoxes = boxTracker.update(combined, nowMs)
            val trackedSkeleton = if (drawSkeleton) skeletonTracker.update(rawSkeleton, nowMs) else null
            onComplete(trackedBoxes, trackedSkeleton)
        }
    }

    fun close() {
        boxTracker.clear()
        skeletonTracker.clear()
        try { faceDetector.close() } catch (_: Exception) {}
        try { selfieSegmenter.close() } catch (_: Exception) {}
        try { poseDetector.close() } catch (_: Exception) {}
        try { mlExecutor.shutdownNow() } catch (_: Exception) {}
    }
}
