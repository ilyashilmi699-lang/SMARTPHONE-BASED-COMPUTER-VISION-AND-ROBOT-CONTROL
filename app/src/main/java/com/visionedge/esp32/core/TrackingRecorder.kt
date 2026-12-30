package com.visionedge.esp32.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records frame-by-frame object tracking results (ID, label, coordinates, velocity, cmd)
 * to a CSV file and exports it to Downloads/VisionEdge on stop.
 */
class TrackingRecorder(private val context: Context) {

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _recordedCount = MutableStateFlow(0)
    val recordedCount: StateFlow<Int> = _recordedCount.asStateFlow()

    private val _elapsedSeconds = MutableStateFlow(0L)
    val elapsedSeconds: StateFlow<Long> = _elapsedSeconds.asStateFlow()

    private val _lastSavedPath = MutableStateFlow<String?>(null)
    val lastSavedPath: StateFlow<String?> = _lastSavedPath.asStateFlow()

    private var writer: BufferedWriter? = null
    private var tempFile: File? = null
    private var currentFileName: String = ""
    private var startTimeMs: Long = 0L

    @Synchronized
    fun start() {
        if (_isRecording.value) return

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        currentFileName = "vision_track_$stamp.csv"
        val file = File(context.cacheDir, currentFileName)
        tempFile = file

        writer = BufferedWriter(FileWriter(file, false)).apply {
            write("timestamp_ms,elapsed_ms,module,track_id,label,extra_value,confidence,x,y,dx,dy,vx,vy,w,cmd\n")
        }

        startTimeMs = System.currentTimeMillis()
        _recordedCount.value = 0
        _elapsedSeconds.value = 0L
        _lastSavedPath.value = null
        _isRecording.value = true
    }

    @Synchronized
    fun record(detections: List<DetectionResult>) {
        if (!_isRecording.value) return
        val w = writer ?: return
        val now = System.currentTimeMillis()
        val elapsed = now - startTimeMs
        _elapsedSeconds.value = elapsed / 1000L

        if (detections.isEmpty()) return

        try {
            for (det in detections) {
                val cx = det.box?.centerX ?: 0.50f
                val cy = det.box?.centerY ?: 0.50f
                val dx = (cx - 0.5f) * 2f
                val dy = (cy - 0.5f) * 2f
                val boxW = det.box?.let { (it.right - it.left).coerceIn(0f, 1f) } ?: 0f

                val safeLabel = csvEscape(det.label)
                val safeExtra = csvEscape(det.extraValue ?: "")
                val safeCmd = csvEscape(det.moveCommand ?: "")
                val trackIdStr = det.trackingId?.toString() ?: ""

                val line = String.format(
                    Locale.US,
                    "%d,%d,%s,%s,%s,%s,%.3f,%.3f,%.3f,%.3f,%.3f,%.4f,%.4f,%.3f,%s\n",
                    now,
                    elapsed,
                    det.moduleId,
                    trackIdStr,
                    safeLabel,
                    safeExtra,
                    det.confidence,
                    cx,
                    cy,
                    dx,
                    dy,
                    det.velocityX,
                    det.velocityY,
                    boxW,
                    safeCmd
                )
                w.write(line)
                _recordedCount.value = _recordedCount.value + 1
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun stop(): String? {
        if (!_isRecording.value) return null
        _isRecording.value = false

        try {
            writer?.flush()
            writer?.close()
        } catch (_: Exception) {
        }
        writer = null

        val source = tempFile ?: return null
        val savedLocation = exportToDownloads(source, currentFileName)
        source.delete()
        tempFile = null
        _lastSavedPath.value = savedLocation
        return savedLocation
    }

    private fun exportToDownloads(source: File, fileName: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/VisionEdge"
                    )
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { out ->
                        source.inputStream().use { input -> input.copyTo(out) }
                    }
                    return "Downloads/VisionEdge/$fileName"
                }
            } catch (_: Exception) {
            }
        }

        val fallbackDir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir,
            "VisionEdge"
        ).apply { mkdirs() }
        val dest = File(fallbackDir, fileName)
        source.copyTo(dest, overwrite = true)
        return dest.absolutePath
    }

    private fun csvEscape(value: String): String {
        return if (value.contains(',') || value.contains('"') || value.contains('\n')) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
    }
}
