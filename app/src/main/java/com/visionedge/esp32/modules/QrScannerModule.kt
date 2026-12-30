package com.visionedge.esp32.modules

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.NormalizedRect
import com.visionedge.esp32.core.VisionFrame
import com.visionedge.esp32.core.VisionModule
import java.util.concurrent.TimeUnit

/**
 * Modular QR & Barcode scanner plugin.
 * Disabled by default; can be toggled at runtime from the Setup tab.
 */
class QrScannerModule : VisionModule {

    override val id: String = "qr"
    override val name: String = "QR / Barcode Reader"
    override val description: String = "Reads QR codes and barcodes and forwards values to ESP32"
    override var isEnabled: Boolean = true

    private val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build()
    )

    override fun process(frame: VisionFrame): List<DetectionResult> {
        return try {
            val image = InputImage.fromBitmap(frame.bitmap, 0)
            val barcodes = Tasks.await(scanner.process(image), 250, TimeUnit.MILLISECONDS)
            val w = frame.bitmap.width.toFloat().coerceAtLeast(1f)
            val h = frame.bitmap.height.toFloat().coerceAtLeast(1f)

            barcodes.mapNotNull { barcode ->
                val raw = barcode.rawValue ?: return@mapNotNull null
                val rect = barcode.boundingBox?.let { b ->
                    NormalizedRect(
                        left = (b.left / w).coerceIn(0f, 1f),
                        top = (b.top / h).coerceIn(0f, 1f),
                        right = (b.right / w).coerceIn(0f, 1f),
                        bottom = (b.bottom / h).coerceIn(0f, 1f)
                    )
                }
                DetectionResult(
                    moduleId = id,
                    label = "QR",
                    confidence = 1.0f,
                    box = rect,
                    extraValue = raw
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    override fun close() {
        scanner.close()
    }
}
