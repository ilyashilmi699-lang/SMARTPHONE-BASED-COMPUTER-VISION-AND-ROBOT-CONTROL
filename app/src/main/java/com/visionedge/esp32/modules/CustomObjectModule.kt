package com.visionedge.esp32.modules

import android.graphics.Bitmap
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.NormalizedRect
import com.visionedge.esp32.core.VisionFrame
import com.visionedge.esp32.core.VisionModule
import com.visionedge.esp32.ml.EmbeddingExtractor
import com.visionedge.esp32.ml.FewShotClassifier

/**
 * Modular custom object detector & few-shot classifier.
 * Crops the active center ROI (matching the UI reticle) and classifies against user-trained classes.
 */
class CustomObjectModule(
    private val extractor: EmbeddingExtractor,
    private val classifier: FewShotClassifier
) : VisionModule {

    override val id: String = "obj"
    override val name: String = "Custom Object Detector"
    override val description: String = "Detects objects trained on-device via few-shot learning"
    override var isEnabled: Boolean = true

    @Volatile
    var confidenceThreshold: Float = 0.80f

    override fun process(frame: VisionFrame): List<DetectionResult> {
        val roiCrop = cropCenterRoi(frame.bitmap)
        val embedding = extractor.extract(roiCrop)
        val prediction = classifier.predict(embedding, confidenceThreshold) ?: return emptyList()

        return listOf(
            DetectionResult(
                moduleId = id,
                label = prediction.label,
                confidence = prediction.confidence,
                box = CENTER_ROI_RECT
            )
        )
    }

    fun captureTrainingSample(frame: VisionFrame, label: String) {
        val roiCrop = cropCenterRoi(frame.bitmap)
        val embedding = extractor.extract(roiCrop)
        classifier.addSample(label, embedding)
    }

    private fun cropCenterRoi(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val left = (w * CENTER_ROI_RECT.left).toInt().coerceIn(0, w - 1)
        val top = (h * CENTER_ROI_RECT.top).toInt().coerceIn(0, h - 1)
        val cropW = (w * (CENTER_ROI_RECT.right - CENTER_ROI_RECT.left)).toInt().coerceIn(1, w - left)
        val cropH = (h * (CENTER_ROI_RECT.bottom - CENTER_ROI_RECT.top)).toInt().coerceIn(1, h - top)
        return Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
    }

    companion object {
        val CENTER_ROI_RECT = NormalizedRect(
            left = 0.20f,
            top = 0.25f,
            right = 0.80f,
            bottom = 0.75f
        )
    }
}
