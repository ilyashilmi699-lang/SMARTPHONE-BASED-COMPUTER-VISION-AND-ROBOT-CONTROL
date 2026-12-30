package com.visionedge.esp32.ml

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class DownloadableModel(
    val id: String,
    val name: String,
    val sizeLabel: String,
    val fileName: String,
    val url: String
)

data class OpenImageClass(
    val mid: String,
    val name: String
)

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Downloading(val itemName: String, val progressPercent: Int) : DownloadState
    data class Error(val message: String) : DownloadState
}

/**
 * Downloads pre-trained .tflite object detectors and the Google Open Images class catalog
 * directly inside the app.
 */
class ModelCatalogManager(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    private val openImagesCsvFile = File(context.filesDir, "openimages_classes.csv")
    private val selectedClassesFile = File(context.filesDir, "selected_openimages_classes.txt")

    val availableModels = listOf(
        DownloadableModel(
            id = "efficientdet_lite0",
            name = "EfficientDet-Lite0 (INT8)",
            sizeLabel = "4.4 MB · Fast",
            fileName = "efficientdet_lite0.tflite",
            url = "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/latest/efficientdet_lite0.tflite"
        ),
        DownloadableModel(
            id = "efficientdet_lite2",
            name = "EfficientDet-Lite2 (INT8)",
            sizeLabel = "7.2 MB · Accurate",
            fileName = "efficientdet_lite2.tflite",
            url = "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite2/int8/latest/efficientdet_lite2.tflite"
        )
    )

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private val _downloadedModelIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedModelIds: StateFlow<Set<String>> = _downloadedModelIds.asStateFlow()

    private val _activeModelId = MutableStateFlow<String?>(null)
    val activeModelId: StateFlow<String?> = _activeModelId.asStateFlow()

    private val _openImagesClasses = MutableStateFlow<List<OpenImageClass>>(emptyList())
    val openImagesClasses: StateFlow<List<OpenImageClass>> = _openImagesClasses.asStateFlow()

    private val _selectedClasses = MutableStateFlow<Set<String>>(emptySet())
    val selectedClasses: StateFlow<Set<String>> = _selectedClasses.asStateFlow()

    init {
        refreshDownloadedModels()
        loadCachedOpenImagesCsv()
        loadSelectedClasses()
    }

    fun getModelFile(modelId: String): File? {
        val spec = availableModels.find { it.id == modelId } ?: return null
        val file = File(modelsDir, spec.fileName)
        return if (file.exists() && file.length() > 0L) file else null
    }

    fun refreshDownloadedModels() {
        val present = availableModels
            .filter { File(modelsDir, it.fileName).let { f -> f.exists() && f.length() > 0L } }
            .map { it.id }
            .toSet()
        _downloadedModelIds.value = present
        if (_activeModelId.value == null && present.isNotEmpty()) {
            _activeModelId.value = present.first()
        } else if (_activeModelId.value !in present) {
            _activeModelId.value = present.firstOrNull()
        }
    }

    fun setActiveModel(modelId: String) {
        if (modelId in _downloadedModelIds.value) {
            _activeModelId.value = modelId
        }
    }

    fun deleteModel(modelId: String) {
        val spec = availableModels.find { it.id == modelId } ?: return
        File(modelsDir, spec.fileName).delete()
        refreshDownloadedModels()
    }

    fun downloadModel(model: DownloadableModel, onComplete: (File) -> Unit = {}) {
        if (_downloadState.value is DownloadState.Downloading) return

        scope.launch {
            val dest = File(modelsDir, model.fileName)
            val tmp = File(modelsDir, "${model.fileName}.tmp")
            try {
                _downloadState.value = DownloadState.Downloading(model.name, 0)
                val conn = (URL(model.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                }
                conn.connect()
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("HTTP ${conn.responseCode}")
                }

                val total = conn.contentLength.toLong().coerceAtLeast(1L)
                var downloaded = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            _downloadState.value = DownloadState.Downloading(model.name, pct)
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                tmp.renameTo(dest)

                refreshDownloadedModels()
                _activeModelId.value = model.id
                _downloadState.value = DownloadState.Idle
                onComplete(dest)
            } catch (e: Exception) {
                tmp.delete()
                _downloadState.value = DownloadState.Error(e.message ?: "Download failed")
            }
        }
    }

    fun fetchOpenImagesCatalog() {
        if (_downloadState.value is DownloadState.Downloading) return

        scope.launch {
            try {
                _downloadState.value = DownloadState.Downloading("Open Images Catalog", 0)
                val conn = (URL(OPEN_IMAGES_CSV_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 30000
                    instanceFollowRedirects = true
                }
                conn.connect()
                if (conn.responseCode !in 200..299) {
                    throw IllegalStateException("HTTP ${conn.responseCode}")
                }

                val csvText = conn.inputStream.bufferedReader().use { it.readText() }
                openImagesCsvFile.writeText(csvText)
                parseOpenImagesCsv(csvText)
                _downloadState.value = DownloadState.Idle
            } catch (e: Exception) {
                _downloadState.value = DownloadState.Error(e.message ?: "Failed to fetch catalog")
            }
        }
    }

    fun toggleClassSelection(className: String) {
        val current = _selectedClasses.value.toMutableSet()
        if (!current.add(className)) {
            current.remove(className)
        }
        _selectedClasses.value = current
        saveSelectedClasses(current)
    }

    fun clearSelectedClasses() {
        _selectedClasses.value = emptySet()
        saveSelectedClasses(emptySet())
    }

    private fun loadCachedOpenImagesCsv() {
        if (!openImagesCsvFile.exists()) return
        try {
            parseOpenImagesCsv(openImagesCsvFile.readText())
        } catch (_: Exception) {
        }
    }

    private fun parseOpenImagesCsv(csvText: String) {
        val list = csvText.lineSequence()
            .mapNotNull { line ->
                val idx = line.indexOf(',')
                if (idx <= 0) return@mapNotNull null
                val mid = line.substring(0, idx).trim()
                val name = line.substring(idx + 1).trim().removeSurrounding("\"")
                if (name.isEmpty()) null else OpenImageClass(mid, name)
            }
            .sortedBy { it.name }
            .toList()
        _openImagesClasses.value = list
    }

    private fun saveSelectedClasses(classes: Set<String>) {
        try {
            selectedClassesFile.writeText(classes.joinToString("\n"))
        } catch (_: Exception) {
        }
    }

    private fun loadSelectedClasses() {
        if (!selectedClassesFile.exists()) return
        try {
            val loaded = selectedClassesFile.readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toSet()
            _selectedClasses.value = loaded
        } catch (_: Exception) {
        }
    }

    companion object {
        const val OPEN_IMAGES_CSV_URL =
            "https://storage.googleapis.com/openimages/v5/class-descriptions-boxable.csv"

        val TFLITE_QUICK_OBJECTS = listOf(
            "person", "bottle", "cell phone", "cup", "laptop",
            "book", "chair", "keyboard", "mouse", "scissors",
            "backpack", "car", "motorcycle", "dog", "cat"
        )
    }
}
