package com.visionedge.esp32.modules

import android.graphics.Bitmap
import android.graphics.Color
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.NormalizedRect
import com.visionedge.esp32.core.VisionFrame
import com.visionedge.esp32.core.VisionModule

/**
 * Modular camera-based Line Follower plugin.
 * Scans the lower ROI strip (y = 0.65..0.90) for a dark line against a lighter floor,
 * computes horizontal offset dx and steering command (LEFT / RIGHT / FWD).
 */
class LineFollowerModule : VisionModule {

    override val id: String = "line"
    override val name: String = "Camera Line Follower"
    override val description: String = "Tracks a dark line in the lower camera strip and outputs dx"
    override var isEnabled: Boolean = false

    override fun process(frame: VisionFrame): List<DetectionResult> {
        val w = 120
        val h = 120
        val scaled = Bitmap.createScaledBitmap(frame.bitmap, w, h, true)

        val yStart = (h * 0.65f).toInt()
        val yEnd = (h * 0.90f).toInt()
        val bandH = (yEnd - yStart).coerceAtLeast(1)
        val pixels = IntArray(w * bandH)
        scaled.getPixels(pixels, 0, w, 0, yStart, w, bandH)

        var totalLum = 0L
        val lum = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val y = (299 * Color.red(px) + 587 * Color.green(px) + 114 * Color.blue(px)) / 1000
            lum[i] = y
            totalLum += y
        }

        val meanLum = (totalLum / lum.size).toInt()
        val threshold = (meanLum - 32).coerceIn(15, 200)

        var sumX = 0L
        var count = 0
        var minX = w
        var maxX = 0

        for (row in 0 until bandH) {
            for (x in 0 until w) {
                if (lum[row * w + x] <= threshold) {
                    sumX += x
                    count++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
        }

        if (count < 12) return emptyList()

        val cx = (sumX.toFloat() / count) / w
        val dx = (cx - 0.5f) * 2f
        val cmd = when {
            dx < -0.18f -> "LEFT"
            dx > 0.18f -> "RIGHT"
            else -> "FWD"
        }

        val left = (minX.toFloat() / w).coerceIn(0f, 1f)
        val right = ((maxX + 1).toFloat() / w).coerceIn(left + 0.02f, 1f)

        return listOf(
            DetectionResult(
                moduleId = id,
                label = "line",
                confidence = (count.toFloat() / (w * bandH * 0.25f)).coerceIn(0.55f, 0.99f),
                box = NormalizedRect(left = left, top = 0.65f, right = right, bottom = 0.90f),
                moveCommand = cmd
            )
        )
    }
}
