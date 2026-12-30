package com.visionedge.esp32.modules

import android.content.Context
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.NormalizedRect
import com.visionedge.esp32.core.VisionFrame
import com.visionedge.esp32.core.VisionModule
import java.io.File

/**
 * Runs a user-downloaded .tflite object detector (e.g. EfficientDet-Lite0 / Lite2)
 * with optional class filtering from the Google Open Images / class picker.
 */
class DownloadedDetectorModule(
    private val context: Context
) : VisionModule {

    override val id: String = "tflite_det"
    override val name: String = "Downloaded TFLite Detector"
    override val description: String = "Runs downloaded EfficientDet model with selected class filter"
    override var isEnabled: Boolean = false

    @Volatile
    var allowedClassesLower: Set<String> = emptySet()

    @Volatile
    var scoreThreshold: Float = 0.45f

    private var detector: ObjectDetector? = null
    private val lock = Any()

    fun loadModel(modelFile: File?) {
        synchronized(lock) {
            detector?.close()
            detector = null
            if (modelFile == null || !modelFile.exists()) return

            try {
                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath(modelFile.absolutePath)
                    .build()
                val options = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.IMAGE)
                    .setMaxResults(6)
                    .setScoreThreshold(scoreThreshold)
                    .build()
                detector = ObjectDetector.createFromOptions(context, options)
                isEnabled = true
            } catch (_: Exception) {
                detector = null
            }
        }
    }

    override fun process(frame: VisionFrame): List<DetectionResult> {
        val currentDetector = synchronized(lock) { detector } ?: return emptyList()
        val bitmap = frame.bitmap
        val w = bitmap.width.toFloat().coerceAtLeast(1f)
        val h = bitmap.height.toFloat().coerceAtLeast(1f)
        val filter = allowedClassesLower

        return try {
            val mpImage = BitmapImageBuilder(bitmap).build()
            val result = currentDetector.detect(mpImage)
            result.detections().mapNotNull { det ->
                val topCat = det.categories().firstOrNull() ?: return@mapNotNull null
                val label = topCat.categoryName().ifBlank { topCat.displayName() }
                if (label.isBlank()) return@mapNotNull null

                if (filter.isNotEmpty() && label.lowercase() !in filter) {
                    return@mapNotNull null
                }

                val box = det.boundingBox()
                DetectionResult(
                    moduleId = id,
                    label = label,
                    confidence = topCat.score(),
                    box = NormalizedRect(
                        left = (box.left / w).coerceIn(0f, 1f),
                        top = (box.top / h).coerceIn(0f, 1f),
                        right = (box.right / w).coerceIn(0f, 1f),
                        bottom = (box.bottom / h).coerceIn(0f, 1f)
                    )
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun close() {
        synchronized(lock) {
            detector?.close()
            detector = null
        }
    }
}
