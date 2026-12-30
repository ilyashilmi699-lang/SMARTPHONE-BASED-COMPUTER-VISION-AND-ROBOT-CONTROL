package com.visionedge.esp32.core

import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight frame-to-frame IoU + label object tracker with box smoothing.
 * Assigns persistent tracking IDs across frames so ESP32-S3 can distinguish
 * continuous object tracking from newly appearing objects.
 */
class SimpleObjectTracker(
    private val iouThreshold: Float = 0.30f,
    private val maxMissedFrames: Int = 4,
    private val smoothingAlpha: Float = 0.65f
) {
    private data class TrackedObject(
        val id: Int,
        var moduleId: String,
        var label: String,
        var box: NormalizedRect,
        var missedFrames: Int = 0
    )

    private val tracks = mutableListOf<TrackedObject>()
    private var nextTrackId = 1

    @Synchronized
    fun update(detections: List<DetectionResult>): List<DetectionResult> {
        if (detections.isEmpty()) {
            val iter = tracks.iterator()
            while (iter.hasNext()) {
                val t = iter.next()
                t.missedFrames++
                if (t.missedFrames > maxMissedFrames) iter.remove()
            }
            return emptyList()
        }

        val matchedTrackIndices = mutableSetOf<Int>()
        val results = ArrayList<DetectionResult>(detections.size)

        for (det in detections) {
            val detBox = det.box
            if (detBox == null || det.moduleId == "qr") {
                results.add(det)
                continue
            }

            var bestIdx = -1
            var bestIou = iouThreshold

            for (i in tracks.indices) {
                if (i in matchedTrackIndices) continue
                val t = tracks[i]
                if (!t.label.equals(det.label, ignoreCase = true)) continue
                val score = iou(t.box, detBox)
                if (score >= bestIou) {
                    bestIou = score
                    bestIdx = i
                }
            }

            if (bestIdx >= 0) {
                matchedTrackIndices.add(bestIdx)
                val track = tracks[bestIdx]
                val prevBox = track.box
                val smoothed = smoothBox(prevBox, detBox)
                val vx = smoothed.centerX - prevBox.centerX
                val vy = smoothed.centerY - prevBox.centerY
                val cmd = computeMoveCommand(smoothed)
                track.box = smoothed
                track.moduleId = det.moduleId
                track.missedFrames = 0
                results.add(
                    det.copy(
                        box = smoothed,
                        trackingId = track.id,
                        velocityX = vx,
                        velocityY = vy,
                        moveCommand = cmd
                    )
                )
            } else {
                val id = nextTrackId++
                tracks.add(
                    TrackedObject(
                        id = id,
                        moduleId = det.moduleId,
                        label = det.label,
                        box = detBox
                    )
                )
                matchedTrackIndices.add(tracks.lastIndex)
                results.add(
                    det.copy(
                        trackingId = id,
                        moveCommand = computeMoveCommand(detBox)
                    )
                )
            }
        }

        // Age unmatched tracks
        for (i in tracks.indices.reversed()) {
            if (i !in matchedTrackIndices) {
                tracks[i].missedFrames++
                if (tracks[i].missedFrames > maxMissedFrames) {
                    tracks.removeAt(i)
                }
            }
        }

        return results
    }

    @Synchronized
    fun reset() {
        tracks.clear()
        nextTrackId = 1
    }

    private fun computeMoveCommand(box: NormalizedRect): String {
        val dx = (box.centerX - 0.5f) * 2f
        val width = (box.right - box.left).coerceIn(0f, 1f)
        return when {
            dx < -0.18f -> "LEFT"
            dx > 0.18f -> "RIGHT"
            width >= 0.55f -> "STOP"
            else -> "FWD"
        }
    }

    private fun smoothBox(prev: NormalizedRect, curr: NormalizedRect): NormalizedRect {
        val a = smoothingAlpha
        val b = 1f - a
        return NormalizedRect(
            left = a * curr.left + b * prev.left,
            top = a * curr.top + b * prev.top,
            right = a * curr.right + b * prev.right,
            bottom = a * curr.bottom + b * prev.bottom
        )
    }

    private fun iou(a: NormalizedRect, b: NormalizedRect): Float {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = max(0f, interRight - interLeft)
        val interH = max(0f, interBottom - interTop)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f

        val areaA = max(0f, a.right - a.left) * max(0f, a.bottom - a.top)
        val areaB = max(0f, b.right - b.left) * max(0f, b.bottom - b.top)
        val union = areaA + areaB - interArea
        return if (union > 0f) interArea / union else 0f
    }
}
