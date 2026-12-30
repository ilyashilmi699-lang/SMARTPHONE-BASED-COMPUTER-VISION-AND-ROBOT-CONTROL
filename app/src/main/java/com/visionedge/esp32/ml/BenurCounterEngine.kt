package com.visionedge.esp32.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.NormalizedRect
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.common.FileUtil
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Shrimp fry (benur udang) detector & counter.
 *
 * Supports:
 * 1. Custom .tflite model exported from Roboflow (teramina/deteksi-benur-udang)
 *    either placed in `assets/benur_udang.tflite` or imported via file picker.
 * 2. Built-in fast adaptive contrast blob detector for immediate out-of-the-box counting
 *    on bright/white counting trays.
 */
class BenurCounterEngine(private val context: Context) {

    enum class Backend { TFLITE_ROBOFLOW, BUILTIN_CV }

    private val importedModelFile = File(context.filesDir, "models/benur_udang.tflite").apply {
        parentFile?.mkdirs()
    }

    private var interpreter: Interpreter? = null
    private var inputWidth: Int = 320
    private var inputHeight: Int = 320
    private var inputType: DataType = DataType.FLOAT32

    val activeBackend: Backend
        get() = if (interpreter != null) Backend.TFLITE_ROBOFLOW else Backend.BUILTIN_CV

    init {
        loadAvailableModel()
    }

    fun loadAvailableModel() {
        closeInterpreter()
        try {
            if (importedModelFile.exists() && importedModelFile.length() > 0L) {
                initInterpreter(Interpreter(importedModelFile, Interpreter.Options().setNumThreads(4)))
                return
            }
            val assets = context.assets.list("")?.toSet() ?: emptySet()
            if (ASSET_MODEL_NAME in assets) {
                val buf = FileUtil.loadMappedFile(context, ASSET_MODEL_NAME)
                initInterpreter(Interpreter(buf, Interpreter.Options().setNumThreads(4)))
            }
        } catch (_: Exception) {
            closeInterpreter()
        }
    }

    fun importModelFromUri(uri: Uri): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(importedModelFile).use { out ->
                    input.copyTo(out)
                }
            } ?: return false
            loadAvailableModel()
            interpreter != null
        } catch (_: Exception) {
            false
        }
    }

    private fun initInterpreter(interp: Interpreter) {
        val inTensor = interp.getInputTensor(0)
        val shape = inTensor.shape() // [1, H, W, 3]
        if (shape.size == 4) {
            inputHeight = shape[1]
            inputWidth = shape[2]
        }
        inputType = inTensor.dataType()
        interpreter = interp
    }

    fun detect(bitmap: Bitmap, sensitivity: Float = 0.5f): List<DetectionResult> {
        val interp = interpreter
        return if (interp != null) {
            detectWithTflite(interp, bitmap, sensitivity)
        } else {
            detectWithAdaptiveCv(bitmap, sensitivity)
        }
    }

    private fun detectWithTflite(
        interp: Interpreter,
        bitmap: Bitmap,
        confThreshold: Float
    ): List<DetectionResult> {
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
                inputBuffer.putFloat(r / 255f)
                inputBuffer.putFloat(g / 255f)
                inputBuffer.putFloat(b / 255f)
            }
        }
        inputBuffer.rewind()

        val outCount = interp.outputTensorCount
        if (outCount >= 4) {
            // Standard SSD TFLite format: boxes [1, N, 4], classes [1, N], scores [1, N], count [1]
            val maxDet = interp.getOutputTensor(0).shape()[1]
            val boxes = Array(1) { Array(maxDet) { FloatArray(4) } }
            val classes = Array(1) { FloatArray(maxDet) }
            val scores = Array(1) { FloatArray(maxDet) }
            val count = FloatArray(1)
            val outputs = mapOf(0 to boxes, 1 to classes, 2 to scores, 3 to count)
            interp.runForMultipleInputsOutputs(arrayOf(inputBuffer), outputs)

            val n = count[0].toInt().coerceIn(0, maxDet)
            val results = mutableListOf<DetectionResult>()
            for (i in 0 until n) {
                val score = scores[0][i]
                if (score < confThreshold) continue
                val b = boxes[0][i]
                results.add(
                    DetectionResult(
                        moduleId = "benur",
                        label = "benur",
                        confidence = score,
                        box = NormalizedRect(
                            left = b[1].coerceIn(0f, 1f),
                            top = b[0].coerceIn(0f, 1f),
                            right = b[3].coerceIn(0f, 1f),
                            bottom = b[2].coerceIn(0f, 1f)
                        )
                    )
                )
            }
            return results
        }

        // Single-tensor YOLO TFLite output: [1, 4+C, N] or [1, N, 4+C]
        val outShape = interp.getOutputTensor(0).shape()
        if (outShape.size != 3) return emptyList()
        val d1 = outShape[1]
        val d2 = outShape[2]
        val raw = Array(1) { Array(d1) { FloatArray(d2) } }
        interp.run(inputBuffer, raw)

        val candidates = mutableListOf<DetectionResult>()
        val transposed = d1 < d2 // [1, 4+C, N]
        val numBoxes = if (transposed) d2 else d1
        val numAttrs = if (transposed) d1 else d2

        for (i in 0 until numBoxes) {
            val cx = if (transposed) raw[0][0][i] else raw[0][i][0]
            val cy = if (transposed) raw[0][1][i] else raw[0][i][1]
            val bw = if (transposed) raw[0][2][i] else raw[0][i][2]
            val bh = if (transposed) raw[0][3][i] else raw[0][i][3]

            var bestScore = 0f
            for (c in 4 until numAttrs) {
                val s = if (transposed) raw[0][c][i] else raw[0][i][c]
                if (s > bestScore) bestScore = s
            }
            if (bestScore < confThreshold) continue

            val normCx = if (cx > 1.5f) cx / inputWidth else cx
            val normCy = if (cy > 1.5f) cy / inputHeight else cy
            val normW = if (bw > 1.5f) bw / inputWidth else bw
            val normH = if (bh > 1.5f) bh / inputHeight else bh

            candidates.add(
                DetectionResult(
                    moduleId = "benur",
                    label = "benur",
                    confidence = bestScore.coerceIn(0f, 1f),
                    box = NormalizedRect(
                        left = (normCx - normW / 2f).coerceIn(0f, 1f),
                        top = (normCy - normH / 2f).coerceIn(0f, 1f),
                        right = (normCx + normW / 2f).coerceIn(0f, 1f),
                        bottom = (normCy + normH / 2f).coerceIn(0f, 1f)
                    )
                )
            )
        }
        return applyNms(candidates, iouThreshold = 0.45f)
    }

    /**
     * Built-in fast adaptive contrast blob detector for counting benur udang on a light tray.
     */
    private fun detectWithAdaptiveCv(bitmap: Bitmap, sensitivity: Float): List<DetectionResult> {
        val size = 180
        val scaled = Bitmap.createScaledBitmap(bitmap, size, size, true)
        val pixels = IntArray(size * size)
        scaled.getPixels(pixels, 0, size, 0, 0, size, size)

        val lum = IntArray(size * size)
        var totalLum = 0L
        for (i in pixels.indices) {
            val px = pixels[i]
            val y = (299 * Color.red(px) + 587 * Color.green(px) + 114 * Color.blue(px)) / 1000
            lum[i] = y
            totalLum += y
        }

        val meanLum = (totalLum / lum.size).toInt()
        // Higher sensitivity detects fainter/smaller benur
        val contrastDelta = (18 + (1f - sensitivity.coerceIn(0.1f, 0.95f)) * 45).toInt()
        val darkThreshold = (meanLum - contrastDelta).coerceIn(15, 220)

        val visited = BooleanArray(size * size)
        val queue = IntArray(size * size)
        val results = mutableListOf<DetectionResult>()

        for (y in 4 until size - 4) {
            for (x in 4 until size - 4) {
                val startIdx = y * size + x
                if (visited[startIdx] || lum[startIdx] > darkThreshold) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var area = 0

                while (head < tail) {
                    val idx = queue[head++]
                    val cx = idx % size
                    val cy = idx / size
                    area++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val neighbors = intArrayOf(idx - 1, idx + 1, idx - size, idx + size)
                    for (n in neighbors) {
                        val nx = n % size
                        val ny = n / size
                        if (nx in 1 until size - 1 && ny in 1 until size - 1 && !visited[n] && lum[n] <= darkThreshold) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                // Filter out tiny sensor noise (<4 px) and large tray edges (>450 px)
                if (area in 4..450) {
                    val bw = (maxX - minX + 1).coerceAtLeast(2)
                    val bh = (maxY - minY + 1).coerceAtLeast(2)
                    if (bw < size / 3 && bh < size / 3) {
                        results.add(
                            DetectionResult(
                                moduleId = "benur",
                                label = "benur",
                                confidence = (0.70f + (area / 100f).coerceAtMost(0.28f)),
                                box = NormalizedRect(
                                    left = (minX.toFloat() / size).coerceIn(0f, 1f),
                                    top = (minY.toFloat() / size).coerceIn(0f, 1f),
                                    right = ((maxX + 1).toFloat() / size).coerceIn(0f, 1f),
                                    bottom = ((maxY + 1).toFloat() / size).coerceIn(0f, 1f)
                                )
                            )
                        )
                    }
                }
                if (results.size >= 250) return results
            }
        }
        return results
    }

    private fun applyNms(boxes: List<DetectionResult>, iouThreshold: Float): List<DetectionResult> {
        val sorted = boxes.sortedByDescending { it.confidence }
        val kept = mutableListOf<DetectionResult>()
        val suppressed = BooleanArray(sorted.size)

        for (i in sorted.indices) {
            if (suppressed[i]) continue
            val a = sorted[i]
            kept.add(a)
            val boxA = a.box ?: continue
            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                val boxB = sorted[j].box ?: continue
                if (iou(boxA, boxB) > iouThreshold) {
                    suppressed[j] = true
                }
            }
        }
        return kept
    }

    private fun iou(a: NormalizedRect, b: NormalizedRect): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interArea = max(0f, interRight - interLeft) * max(0f, interBottom - interTop)
        if (interArea <= 0f) return 0f
        val areaA = (a.right - a.left) * (a.bottom - a.top)
        val areaB = (b.right - b.left) * (b.bottom - b.top)
        val union = areaA + areaB - interArea
        return if (union > 0f) interArea / union else 0f
    }

    private fun closeInterpreter() {
        interpreter?.close()
        interpreter = null
    }

    fun close() {
        closeInterpreter()
    }

    companion object {
        const val ASSET_MODEL_NAME = "benur_udang.tflite"
    }
}

/**
 * Nearest-centroid tracker tuned for small, fast-moving shrimp fry (benur udang).
 * Tracks unique IDs across consecutive live or video frames and counts confirmed unique benur.
 */
class BenurTracker(
    private val maxNormalizedDistance: Float = 0.08f,
    private val maxMissedFrames: Int = 3,
    private val minConfirmedFrames: Int = 2
) {
    private data class Track(
        val id: Int,
        var cx: Float,
        var cy: Float,
        var hits: Int = 1,
        var missed: Int = 0
    )

    private val tracks = mutableListOf<Track>()
    private var nextId = 1
    private val confirmedIds = mutableSetOf<Int>()

    val totalConfirmedCount: Int
        @Synchronized get() = confirmedIds.size

    @Synchronized
    fun reset() {
        tracks.clear()
        confirmedIds.clear()
        nextId = 1
    }

    @Synchronized
    fun update(detections: List<DetectionResult>): List<DetectionResult> {
        if (detections.isEmpty()) {
            val iter = tracks.iterator()
            while (iter.hasNext()) {
                val t = iter.next()
                t.missed++
                if (t.missed > maxMissedFrames) iter.remove()
            }
            return emptyList()
        }

        val maxDistSq = maxNormalizedDistance * maxNormalizedDistance
        val matched = mutableSetOf<Int>()
        val output = ArrayList<DetectionResult>(detections.size)

        for (det in detections) {
            val box = det.box ?: continue
            val cx = box.centerX
            val cy = box.centerY

            var bestIdx = -1
            var bestDistSq = maxDistSq

            for (i in tracks.indices) {
                if (i in matched) continue
                val t = tracks[i]
                val dx = cx - t.cx
                val dy = cy - t.cy
                val dSq = dx * dx + dy * dy
                if (dSq <= bestDistSq) {
                    bestDistSq = dSq
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                matched.add(bestIdx)
                val t = tracks[bestIdx]
                t.cx = cx
                t.cy = cy
                t.hits++
                t.missed = 0
                if (t.hits >= minConfirmedFrames) {
                    confirmedIds.add(t.id)
                }
                output.add(det.copy(trackingId = t.id))
            } else {
                val id = nextId++
                val t = Track(id = id, cx = cx, cy = cy, hits = 1, missed = 0)
                tracks.add(t)
                matched.add(tracks.lastIndex)
                if (minConfirmedFrames <= 1) confirmedIds.add(id)
                output.add(det.copy(trackingId = id))
            }
        }

        for (i in tracks.indices.reversed()) {
            if (i !in matched) {
                tracks[i].missed++
                if (tracks[i].missed > maxMissedFrames) {
                    tracks.removeAt(i)
                }
            }
        }

        return output
    }
}
