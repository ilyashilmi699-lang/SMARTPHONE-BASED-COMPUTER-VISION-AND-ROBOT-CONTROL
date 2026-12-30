package com.visionedge.esp32.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Extracts an L2-normalized feature vector from a cropped object Bitmap.
 *
 * If `assets/feature_extractor.tflite` is present, TensorFlow Lite is used automatically.
 * Otherwise, a fast 64-dim spatial color + edge descriptor is used so on-device training
 * works immediately out of the box without requiring external model downloads.
 */
class EmbeddingExtractor(context: Context) {

    enum class Backend { TFLITE, BUILTIN_DESCRIPTOR }

    private var interpreter: Interpreter? = null
    private var inputWidth: Int = 224
    private var inputHeight: Int = 224
    private var inputType: DataType = DataType.FLOAT32
    private var outputDim: Int = 64

    val activeBackend: Backend
        get() = if (interpreter != null) Backend.TFLITE else Backend.BUILTIN_DESCRIPTOR

    init {
        try {
            val assetList = context.assets.list("")?.toSet() ?: emptySet()
            if (MODEL_ASSET_NAME in assetList) {
                val modelBuffer = FileUtil.loadMappedFile(context, MODEL_ASSET_NAME)
                val options = Interpreter.Options().apply { setNumThreads(4) }
                val interp = Interpreter(modelBuffer, options)
                val inTensor = interp.getInputTensor(0)
                val inShape = inTensor.shape() // [1, H, W, 3]
                if (inShape.size == 4) {
                    inputHeight = inShape[1]
                    inputWidth = inShape[2]
                }
                inputType = inTensor.dataType()
                val outShape = interp.getOutputTensor(0).shape()
                outputDim = outShape.last()
                interpreter = interp
            }
        } catch (_: Exception) {
            interpreter = null
        }
    }

    fun extract(bitmap: Bitmap): FloatArray {
        val interp = interpreter
        return if (interp != null) {
            extractWithTflite(interp, bitmap)
        } else {
            extractSpatialDescriptor(bitmap)
        }
    }

    private fun extractWithTflite(interp: Interpreter, bitmap: Bitmap): FloatArray {
        val scaled = Bitmap.createScaledBitmap(bitmap, inputWidth, inputHeight, true)
        val pixels = IntArray(inputWidth * inputHeight)
        scaled.getPixels(pixels, 0, inputWidth, 0, 0, inputWidth, inputHeight)

        val byteCount = if (inputType == DataType.UINT8) {
            inputWidth * inputHeight * 3
        } else {
            inputWidth * inputHeight * 3 * 4
        }
        val inputBuffer = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())

        for (px in pixels) {
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            if (inputType == DataType.UINT8) {
                inputBuffer.put(r.toByte())
                inputBuffer.put(g.toByte())
                inputBuffer.put(b.toByte())
            } else {
                inputBuffer.putFloat((r - 127.5f) / 127.5f)
                inputBuffer.putFloat((g - 127.5f) / 127.5f)
                inputBuffer.putFloat((b - 127.5f) / 127.5f)
            }
        }
        inputBuffer.rewind()

        val output = Array(1) { FloatArray(outputDim) }
        interp.run(inputBuffer, output)
        return l2Normalize(output[0])
    }

    /**
     * Zero-centered 4x4 spatial RGB + edge + 16-bin Hue/Sat descriptor (80 floats).
     * Zero-centering prevents unrelated objects from clustering in the same positive
     * quadrant with artificially high cosine similarity.
     */
    private fun extractSpatialDescriptor(bitmap: Bitmap): FloatArray {
        val size = 48
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)

        val grid = 4
        val cellSize = size / grid
        val spatialCount = grid * grid * 4 // 64
        val hueBins = 16
        val features = FloatArray(spatialCount + hueBins)
        val hsv = FloatArray(3)

        for (gy in 0 until grid) {
            for (gx in 0 until grid) {
                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var sumEdge = 0f
                var count = 0

                val startY = gy * cellSize
                val startX = gx * cellSize
                for (y in startY until startY + cellSize) {
                    for (x in startX until startX + cellSize) {
                        val idx = y * size + x
                        val px = pixels[idx]
                        val r = Color.red(px) / 255f
                        val g = Color.green(px) / 255f
                        val b = Color.blue(px) / 255f
                        sumR += r
                        sumG += g
                        sumB += b

                        Color.colorToHSV(px, hsv)
                        if (hsv[1] > 0.15f && hsv[2] > 0.12f) {
                            val bin = ((hsv[0] / 360f) * hueBins).toInt().coerceIn(0, hueBins - 1)
                            features[spatialCount + bin] += hsv[1]
                        }

                        if (x + 1 < size && y + 1 < size) {
                            val pxRight = pixels[y * size + (x + 1)]
                            val pxDown = pixels[(y + 1) * size + x]
                            val lum = 0.299f * r + 0.587f * g + 0.114f * b
                            val lumR = (0.299f * Color.red(pxRight) + 0.587f * Color.green(pxRight) + 0.114f * Color.blue(pxRight)) / 255f
                            val lumD = (0.299f * Color.red(pxDown) + 0.587f * Color.green(pxDown) + 0.114f * Color.blue(pxDown)) / 255f
                            sumEdge += abs(lum - lumR) + abs(lum - lumD)
                        }
                        count++
                    }
                }

                val base = (gy * grid + gx) * 4
                val inv = 1f / count.coerceAtLeast(1)
                // Center around 0.5 so dark vs bright regions produce opposite signs
                features[base] = (sumR * inv) - 0.5f
                features[base + 1] = (sumG * inv) - 0.5f
                features[base + 2] = (sumB * inv) - 0.5f
                features[base + 3] = (sumEdge * inv) - 0.12f
            }
        }

        // Normalize hue histogram into [-0.25 .. +0.75]
        val totalPx = (size * size).toFloat()
        for (b in 0 until hueBins) {
            features[spatialCount + b] = (features[spatialCount + b] / totalPx) * 4f - 0.10f
        }

        return l2Normalize(features)
    }

    fun close() {
        interpreter?.close()
        interpreter = null
    }

    companion object {
        const val MODEL_ASSET_NAME = "feature_extractor.tflite"

        fun l2Normalize(vec: FloatArray): FloatArray {
            var normSq = 0f
            for (v in vec) normSq += v * v
            val norm = sqrt(normSq)
            if (norm <= 1e-6f) return vec
            return FloatArray(vec.size) { i -> vec[i] / norm }
        }
    }
}
