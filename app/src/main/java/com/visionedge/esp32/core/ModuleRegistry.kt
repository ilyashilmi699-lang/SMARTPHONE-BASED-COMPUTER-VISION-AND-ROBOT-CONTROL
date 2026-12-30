package com.visionedge.esp32.core

import java.util.concurrent.CopyOnWriteArrayList

data class ModuleInfo(
    val id: String,
    val name: String,
    val description: String,
    val isEnabled: Boolean
)

/**
 * Central registry for pluggable VisionModule instances.
 * Adding a new capability (e.g. OCR, Color, ArUco) only requires registering a VisionModule here.
 */
class ModuleRegistry {
    private val modules = CopyOnWriteArrayList<VisionModule>()

    fun register(module: VisionModule) {
        if (modules.none { it.id == module.id }) {
            modules.add(module)
        }
    }

    fun setModuleEnabled(moduleId: String, enabled: Boolean) {
        modules.find { it.id == moduleId }?.isEnabled = enabled
    }

    fun listModules(): List<ModuleInfo> = modules.map {
        ModuleInfo(
            id = it.id,
            name = it.name,
            description = it.description,
            isEnabled = it.isEnabled
        )
    }

    fun processFrame(frame: VisionFrame): List<DetectionResult> {
        val results = mutableListOf<DetectionResult>()
        for (module in modules) {
            if (module.isEnabled) {
                results.addAll(module.process(frame))
            }
        }
        return results
    }

    fun closeAll() {
        modules.forEach { it.close() }
    }
}
