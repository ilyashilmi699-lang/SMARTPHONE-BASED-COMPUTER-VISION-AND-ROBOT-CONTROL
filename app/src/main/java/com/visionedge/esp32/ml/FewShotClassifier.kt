package com.visionedge.esp32.ml

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class TrainedClassSummary(
    val label: String,
    val sampleCount: Int
)

data class ClassificationPrediction(
    val label: String,
    val confidence: Float
)

/**
 * On-device few-shot / prototype classifier.
 * Learns immediately from 1+ captured camera samples per class and persists to JSON.
 */
class FewShotClassifier(context: Context) {

    private val storageFile = File(context.filesDir, "trained_classes.json")
    private val classSamples = ConcurrentHashMap<String, MutableList<FloatArray>>()
    private val classCentroids = ConcurrentHashMap<String, FloatArray>()

    init {
        loadFromDisk()
    }

    @Synchronized
    fun addSample(rawLabel: String, embedding: FloatArray) {
        val label = rawLabel.trim()
        if (label.isEmpty()) return

        val normalized = EmbeddingExtractor.l2Normalize(embedding)
        val list = classSamples.getOrPut(label) { mutableListOf() }
        list.add(normalized)
        recomputeCentroid(label, list)
        saveToDisk()
    }

    @Synchronized
    fun removeClass(label: String) {
        classSamples.remove(label)
        classCentroids.remove(label)
        saveToDisk()
    }

    @Synchronized
    fun clearAll() {
        classSamples.clear()
        classCentroids.clear()
        saveToDisk()
    }

    @Synchronized
    fun exportJsonString(): String {
        val root = JSONObject()
        for ((label, samples) in classSamples) {
            val arr = JSONArray()
            for (vec in samples) {
                val vArr = JSONArray()
                for (v in vec) vArr.put(v.toDouble())
                arr.put(vArr)
            }
            root.put(label, arr)
        }
        return root.toString()
    }

    @Synchronized
    fun importJsonString(jsonText: String): Int {
        return try {
            val root = JSONObject(jsonText)
            val keys = root.keys()
            var importedClasses = 0
            while (keys.hasNext()) {
                val label = keys.next().trim()
                if (label.isEmpty()) continue
                val arr = root.getJSONArray(label)
                val list = mutableListOf<FloatArray>()
                for (i in 0 until arr.length()) {
                    val vArr = arr.getJSONArray(i)
                    val vec = FloatArray(vArr.length()) { j -> vArr.getDouble(j).toFloat() }
                    list.add(EmbeddingExtractor.l2Normalize(vec))
                }
                if (list.isNotEmpty()) {
                    classSamples[label] = list
                    recomputeCentroid(label, list)
                    importedClasses++
                }
            }
            if (importedClasses > 0) saveToDisk()
            importedClasses
        } catch (_: Exception) {
            0
        }
    }

    fun getTrainedClasses(): List<TrainedClassSummary> {
        return classSamples.entries
            .map { TrainedClassSummary(it.key, it.value.size) }
            .sortedBy { it.label }
    }

    fun predict(embedding: FloatArray, minConfidence: Float = 0.80f): ClassificationPrediction? {
        if (classCentroids.isEmpty()) return null
        val query = EmbeddingExtractor.l2Normalize(embedding)

        var bestLabel: String? = null
        var bestScore = -1f
        var secondBestScore = -1f
        var validClassCount = 0

        for ((label, centroid) in classCentroids) {
            if (centroid.size != query.size) continue
            validClassCount++
            val centroidSim = cosineSimilarity(query, centroid)

            // Blend centroid similarity with nearest-sample similarity for sharper few-shot boundaries
            val samples = classSamples[label].orEmpty()
            var maxSampleSim = -1f
            for (s in samples) {
                if (s.size == query.size) {
                    val sim = cosineSimilarity(query, s)
                    if (sim > maxSampleSim) maxSampleSim = sim
                }
            }

            val blended = 0.65f * centroidSim + 0.35f * maxSampleSim
            if (blended > bestScore) {
                secondBestScore = bestScore
                bestScore = blended
                bestLabel = label
            } else if (blended > secondBestScore) {
                secondBestScore = blended
            }
        }

        val label = bestLabel ?: return null
        if (bestScore < minConfidence) return null
        if (validClassCount >= 2 && (bestScore - secondBestScore) < 0.05f) return null

        return ClassificationPrediction(label = label, confidence = bestScore.coerceIn(0f, 1f))
    }

    private fun recomputeCentroid(label: String, samples: List<FloatArray>) {
        if (samples.isEmpty()) return
        val dim = samples.first().size
        val sum = FloatArray(dim)
        for (s in samples) {
            if (s.size == dim) {
                for (i in 0 until dim) sum[i] += s[i]
            }
        }
        classCentroids[label] = EmbeddingExtractor.l2Normalize(sum)
    }

    private fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    private fun saveToDisk() {
        try {
            val root = JSONObject()
            for ((label, samples) in classSamples) {
                val arr = JSONArray()
                for (vec in samples) {
                    val vArr = JSONArray()
                    for (v in vec) vArr.put(v.toDouble())
                    arr.put(vArr)
                }
                root.put(label, arr)
            }
            storageFile.writeText(root.toString())
        } catch (_: Exception) {
        }
    }

    private fun loadFromDisk() {
        if (!storageFile.exists()) return
        try {
            val root = JSONObject(storageFile.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val label = keys.next()
                val arr = root.getJSONArray(label)
                val list = mutableListOf<FloatArray>()
                for (i in 0 until arr.length()) {
                    val vArr = arr.getJSONArray(i)
                    val vec = FloatArray(vArr.length()) { j -> vArr.getDouble(j).toFloat() }
                    list.add(vec)
                }
                if (list.isNotEmpty()) {
                    classSamples[label] = list
                    recomputeCentroid(label, list)
                }
            }
        } catch (_: Exception) {
        }
    }
}
