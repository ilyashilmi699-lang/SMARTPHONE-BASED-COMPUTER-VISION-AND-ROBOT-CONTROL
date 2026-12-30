package com.visionedge.esp32.core

import android.graphics.Bitmap

/**
 * Normalized bounding box in [0f..1f] image coordinates.
 */
data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

/**
 * Upright camera frame passed to all enabled vision modules.
 */
data class VisionFrame(
    val bitmap: Bitmap,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Standardized output produced by any VisionModule.
 */
data class DetectionResult(
    val moduleId: String,
    val label: String,
    val confidence: Float,
    val box: NormalizedRect? = null,
    val extraValue: String? = null,
    val trackingId: Int? = null,
    val velocityX: Float = 0f,
    val velocityY: Float = 0f,
    val moveCommand: String? = null,
    val gridCol: Int? = null,
    val gridRow: Int? = null,
    val divOffsetX: Int? = null,
    val pwmLeft: Int? = null,
    val pwmRight: Int? = null
) {
    fun toEsp32Json(): String {
        val safeLabel = label.replace("\"", "\\\"")
        val cx = box?.centerX ?: 0.50f
        val cy = box?.centerY ?: 0.50f
        val dx = (cx - 0.5f) * 2f // -1.0 (far left) .. +1.0 (far right)
        val dy = (cy - 0.5f) * 2f // -1.0 (top) .. +1.0 (bottom)
        val boxW = box?.let { (it.right - it.left).coerceIn(0f, 1f) } ?: 0f

        val cxStr = String.format(java.util.Locale.US, "%.2f", cx)
        val cyStr = String.format(java.util.Locale.US, "%.2f", cy)
        val dxStr = String.format(java.util.Locale.US, "%.2f", dx)
        val dyStr = String.format(java.util.Locale.US, "%.2f", dy)
        val vxStr = String.format(java.util.Locale.US, "%.3f", velocityX)
        val vyStr = String.format(java.util.Locale.US, "%.3f", velocityY)
        val wStr = String.format(java.util.Locale.US, "%.2f", boxW)
        val conf = String.format(java.util.Locale.US, "%.2f", confidence)
        val idField = trackingId?.let { """"id":$it,""" } ?: ""
        val cmdField = moveCommand?.let { ""","cmd":"$it"""" } ?: ""
        val gridField = if (gridCol != null && gridRow != null && divOffsetX != null && pwmLeft != null && pwmRight != null) {
            ""","gx":$gridCol,"gy":$gridRow,"div":$divOffsetX,"pL":$pwmLeft,"pR":$pwmRight"""
        } else {
            ""
        }

        return if (extraValue != null) {
            val safeVal = extraValue.replace("\"", "\\\"")
            """{"m":"$moduleId",$idField"l":"$safeLabel","v":"$safeVal","c":$conf,"x":$cxStr,"y":$cyStr,"dx":$dxStr,"dy":$dyStr,"vx":$vxStr,"vy":$vyStr,"w":$wStr$cmdField$gridField}"""
        } else {
            """{"m":"$moduleId",$idField"l":"$safeLabel","c":$conf,"x":$cxStr,"y":$cyStr,"dx":$dxStr,"dy":$dyStr,"vx":$vxStr,"vy":$vyStr,"w":$wStr$cmdField$gridField}"""
        }
    }
}

/**
 * Plugin contract for modular vision capabilities (Object Detection, QR, OCR, Color, etc.).
 */
interface VisionModule {
    val id: String
    val name: String
    val description: String
    var isEnabled: Boolean

    fun process(frame: VisionFrame): List<DetectionResult>

    fun close() {}
}
