package com.visionedge.esp32.modules

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.NormalizedRect
import com.visionedge.esp32.core.VisionFrame
import com.visionedge.esp32.core.VisionModule
import java.util.concurrent.TimeUnit

/**
 * Pre-trained general object detector + 400+ class labeler (person, bottle, phone, pen, etc.).
 * Models are bundled automatically by Google ML Kit via Gradle — no manual .tflite download needed.
 */
class PretrainedObjectModule : VisionModule {

    override val id: String = "pretrained"
    override val name: String = "Pre-trained Objects (400+)"
    override val description: String = "Detects everyday objects (person, bottle, phone, pen, etc.)"
    override var isEnabled: Boolean = true

    private val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .build()
    )

    private val imageLabeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.55f)
            .build()
    )

    override fun process(frame: VisionFrame): List<DetectionResult> {
        val bitmap = frame.bitmap
        val w = bitmap.width.toFloat().coerceAtLeast(1f)
        val h = bitmap.height.toFloat().coerceAtLeast(1f)

        return try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val detectedObjects = Tasks.await(objectDetector.process(image), 250, TimeUnit.MILLISECONDS)

            val results = mutableListOf<DetectionResult>()
            for (obj in detectedObjects.take(2)) {
                val box = obj.boundingBox
                val left = box.left.coerceIn(0, bitmap.width - 1)
                val top = box.top.coerceIn(0, bitmap.height - 1)
                val cropW = box.width().coerceIn(1, bitmap.width - left)
                val cropH = box.height().coerceIn(1, bitmap.height - top)

                if (cropW < 24 || cropH < 24) continue

                val crop = Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
                val labels = Tasks.await(
                    imageLabeler.process(InputImage.fromBitmap(crop, 0)),
                    120,
                    TimeUnit.MILLISECONDS
                )
                val topLabel = labels.firstOrNull() ?: continue

                results.add(
                    DetectionResult(
                        moduleId = id,
                        label = topLabel.text,
                        confidence = topLabel.confidence,
                        box = NormalizedRect(
                            left = (left / w).coerceIn(0f, 1f),
                            top = (top / h).coerceIn(0f, 1f),
                            right = ((left + cropW) / w).coerceIn(0f, 1f),
                            bottom = ((top + cropH) / h).coerceIn(0f, 1f)
                        )
                    )
                )
            }

            // Fallback: if no isolated box was proposed, label the overall scene if confident
            if (results.isEmpty()) {
                val sceneLabels = Tasks.await(imageLabeler.process(image), 150, TimeUnit.MILLISECONDS)
                val topScene = sceneLabels.firstOrNull { it.confidence >= 0.70f }
                if (topScene != null) {
                    results.add(
                        DetectionResult(
                            moduleId = id,
                            label = topScene.text,
                            confidence = topScene.confidence,
                            box = null
                        )
                    )
                }
            }

            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun close() {
        objectDetector.close()
        imageLabeler.close()
    }
}
