package com.visionedge.esp32

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.visionedge.esp32.bluetooth.BleDeviceItem
import com.visionedge.esp32.bluetooth.BluetoothBleManager
import com.visionedge.esp32.bluetooth.BluetoothSppManager
import com.visionedge.esp32.bluetooth.BtConnectionState
import com.visionedge.esp32.bluetooth.Esp32Telemetry
import com.visionedge.esp32.bluetooth.PairedDevice
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.core.ModuleInfo
import com.visionedge.esp32.core.ModuleRegistry
import com.visionedge.esp32.core.SimpleObjectTracker
import com.visionedge.esp32.core.TrackingRecorder
import com.visionedge.esp32.core.VisionFrame
import com.visionedge.esp32.imu.ImuFilterType
import com.visionedge.esp32.imu.ImuReading
import com.visionedge.esp32.imu.ImuSensorEngine
import com.visionedge.esp32.ml.BenurCounterEngine
import com.visionedge.esp32.ml.BenurTracker
import com.visionedge.esp32.ml.DownloadState
import com.visionedge.esp32.ml.DownloadableModel
import com.visionedge.esp32.ml.EmbeddingExtractor
import com.visionedge.esp32.ml.FewShotClassifier
import com.visionedge.esp32.ml.ModelCatalogManager
import com.visionedge.esp32.ml.OpenImageClass
import com.visionedge.esp32.ml.TrainedClassSummary
import com.visionedge.esp32.modules.CustomObjectModule
import com.visionedge.esp32.modules.DownloadedDetectorModule
import com.visionedge.esp32.modules.LineFollowerModule
import com.visionedge.esp32.modules.PretrainedObjectModule
import com.visionedge.esp32.modules.QrScannerModule
import com.visionedge.esp32.usb.UsbCdcManager
import com.visionedge.esp32.usb.UsbDeviceItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class AppTab { DETECT, TRAIN, IMU, TUNER, BENUR, SETUP }
enum class BtTransportMode { BLE, SPP, USB_CDC }
enum class TunerProfile(val label: String) {
    LF("LF"),
    SUMO("Sumo"),
    GENERAL("General")
}

data class LfTunerConfig(
    val kp: Float = 2.40f,
    val ki: Float = 0.05f,
    val kd: Float = 0.85f,
    val basePwm: Int = 160,
    val maxPwm: Int = 230,
    val turnBoost: Int = 35,
    val sensorThreshold: Int = 1800,
    val invertLine: Boolean = false
)

data class SumoTunerConfig(
    val searchPwm: Int = 120,
    val attackPwm: Int = 240,
    val reversePwm: Int = 170,
    val opponentDistCm: Int = 35,
    val edgeThreshold: Int = 2200,
    val turnAwayMs: Int = 320,
    val startDelayMs: Int = 5000
)
enum class DriveType(val label: String) {
    STANDARD("Standard"),
    MECANUM("Mecanum"),
    OMNI("Omni")
}

data class BenurCompletionSummary(
    val finalCount: Int,
    val peakCount: Int,
    val durationSec: Long,
    val reachedTarget: Boolean
)

data class UploadedBenurPhoto(
    val name: String,
    val bitmap: Bitmap,
    val detections: List<DetectionResult>
)

class VisionViewModel(application: Application) : AndroidViewModel(application) {

    val catalog = ModelCatalogManager(application)

    private val extractor = EmbeddingExtractor(application)
    private val classifier = FewShotClassifier(application)
    private val objectModule = CustomObjectModule(extractor, classifier)
    private val pretrainedModule = PretrainedObjectModule()
    private val downloadedDetector = DownloadedDetectorModule(application)
    private val lineFollowerModule = LineFollowerModule()
    private val qrModule = QrScannerModule()
    private val registry = ModuleRegistry().apply {
        register(downloadedDetector)
        register(pretrainedModule)
        register(objectModule)
        register(lineFollowerModule)
        register(qrModule)
    }

    val bluetooth = BluetoothSppManager(application)
    val ble = BluetoothBleManager(application)
    val usbCdc = UsbCdcManager(application)

    private val _transportMode = MutableStateFlow(BtTransportMode.BLE)
    val transportMode: StateFlow<BtTransportMode> = _transportMode.asStateFlow()

    private val _activeTab = MutableStateFlow(AppTab.DETECT)
    val activeTab: StateFlow<AppTab> = _activeTab.asStateFlow()

    private val _detections = MutableStateFlow<List<DetectionResult>>(emptyList())
    val detections: StateFlow<List<DetectionResult>> = _detections.asStateFlow()

    private val _latencyMs = MutableStateFlow(0L)
    val latencyMs: StateFlow<Long> = _latencyMs.asStateFlow()

    private val _modules = MutableStateFlow(registry.listModules())
    val modules: StateFlow<List<ModuleInfo>> = _modules.asStateFlow()

    private val _trainedClasses = MutableStateFlow(classifier.getTrainedClasses())
    val trainedClasses: StateFlow<List<TrainedClassSummary>> = _trainedClasses.asStateFlow()

    private val trainLabeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.50f)
            .build()
    )

    private val _trainSuggestions = MutableStateFlow<List<String>>(emptyList())
    val trainSuggestions: StateFlow<List<String>> = _trainSuggestions.asStateFlow()

    private val _confidenceThreshold = MutableStateFlow(objectModule.confidenceThreshold)
    val confidenceThreshold: StateFlow<Float> = _confidenceThreshold.asStateFlow()

    private val _txIntervalMs = MutableStateFlow(bluetooth.minSendIntervalMs)
    val txIntervalMs: StateFlow<Long> = _txIntervalMs.asStateFlow()

    private val _autoSendToEsp32 = MutableStateFlow(true)
    val autoSendToEsp32: StateFlow<Boolean> = _autoSendToEsp32.asStateFlow()

    private val _trackingEnabled = MutableStateFlow(true)
    val trackingEnabled: StateFlow<Boolean> = _trackingEnabled.asStateFlow()

    private val _useFrontCamera = MutableStateFlow(false)
    val useFrontCamera: StateFlow<Boolean> = _useFrontCamera.asStateFlow()

    private val prefs = application.getSharedPreferences("vision_edge_prefs", Context.MODE_PRIVATE)
    private val tracker = SimpleObjectTracker()
    private val recorder = TrackingRecorder(application)
    private val benurEngine = BenurCounterEngine(application)
    private val imuEngine = ImuSensorEngine(application)

    private val _showBenurTab = MutableStateFlow(false)
    val showBenurTab: StateFlow<Boolean> = _showBenurTab.asStateFlow()

    private val _driveType = MutableStateFlow(
        DriveType.entries.find { it.name == prefs.getString("drive_type", DriveType.STANDARD.name) }
            ?: DriveType.STANDARD
    )
    val driveType: StateFlow<DriveType> = _driveType.asStateFlow()

    val imuReading: StateFlow<ImuReading> = imuEngine.reading
    val imuFilterType: StateFlow<ImuFilterType> = imuEngine.filterType
    val imuMirrorX: StateFlow<Boolean> = imuEngine.mirrorX
    val imuMirrorY: StateFlow<Boolean> = imuEngine.mirrorY
    val imuMirrorZ: StateFlow<Boolean> = imuEngine.mirrorZ

    private val _imuStreamEnabled = MutableStateFlow(false)
    val imuStreamEnabled: StateFlow<Boolean> = _imuStreamEnabled.asStateFlow()

    private val _manualDriveMode = MutableStateFlow(false)
    val manualDriveMode: StateFlow<Boolean> = _manualDriveMode.asStateFlow()

    private val _holonomicAnalogMode = MutableStateFlow(true)
    val holonomicAnalogMode: StateFlow<Boolean> = _holonomicAnalogMode.asStateFlow()

    private val _pidKp = MutableStateFlow(1.2f)
    val pidKp: StateFlow<Float> = _pidKp.asStateFlow()

    private val _pidKd = MutableStateFlow(0.25f)
    val pidKd: StateFlow<Float> = _pidKd.asStateFlow()

    private val _motorBaseSpeed = MutableStateFlow(160)
    val motorBaseSpeed: StateFlow<Int> = _motorBaseSpeed.asStateFlow()

    private val _gridEnabled = MutableStateFlow(prefs.getBoolean("grid_enabled", true))
    val gridEnabled: StateFlow<Boolean> = _gridEnabled.asStateFlow()

    private val _gridDivisions = MutableStateFlow(prefs.getInt("grid_divisions", 5))
    val gridDivisions: StateFlow<Int> = _gridDivisions.asStateFlow()

    private val _pwmStepPerDiv = MutableStateFlow(prefs.getInt("pwm_step_per_div", 25))
    val pwmStepPerDiv: StateFlow<Int> = _pwmStepPerDiv.asStateFlow()

    private val _tunerProfile = MutableStateFlow(TunerProfile.LF)
    val tunerProfile: StateFlow<TunerProfile> = _tunerProfile.asStateFlow()

    private val _lfConfig = MutableStateFlow(LfTunerConfig())
    val lfConfig: StateFlow<LfTunerConfig> = _lfConfig.asStateFlow()

    private val _sumoConfig = MutableStateFlow(SumoTunerConfig())
    val sumoConfig: StateFlow<SumoTunerConfig> = _sumoConfig.asStateFlow()

    private val _tunerStatus = MutableStateFlow("Ready — adjust parameters and tap Send")
    val tunerStatus: StateFlow<String> = _tunerStatus.asStateFlow()
    private val benurTracker = BenurTracker()

    private val _benurIsCounting = MutableStateFlow(false)
    val benurIsCounting: StateFlow<Boolean> = _benurIsCounting.asStateFlow()

    private val _benurLiveCount = MutableStateFlow(0)
    val benurLiveCount: StateFlow<Int> = _benurLiveCount.asStateFlow()

    private val _benurPeakCount = MutableStateFlow(0)
    val benurPeakCount: StateFlow<Int> = _benurPeakCount.asStateFlow()

    private val _benurDetections = MutableStateFlow<List<DetectionResult>>(emptyList())
    val benurDetections: StateFlow<List<DetectionResult>> = _benurDetections.asStateFlow()

    private val _benurSensitivity = MutableStateFlow(0.55f)
    val benurSensitivity: StateFlow<Float> = _benurSensitivity.asStateFlow()

    private val _benurTargetCount = MutableStateFlow(0)
    val benurTargetCount: StateFlow<Int> = _benurTargetCount.asStateFlow()

    private val _benurCompletedSummary = MutableStateFlow<BenurCompletionSummary?>(null)
    val benurCompletedSummary: StateFlow<BenurCompletionSummary?> = _benurCompletedSummary.asStateFlow()

    private val _benurBackendName = MutableStateFlow(benurBackendText())
    val benurBackendName: StateFlow<String> = _benurBackendName.asStateFlow()

    private val _benurUploadedPhotos = MutableStateFlow<List<UploadedBenurPhoto>>(emptyList())
    val benurUploadedPhotos: StateFlow<List<UploadedBenurPhoto>> = _benurUploadedPhotos.asStateFlow()

    private val _benurSelectedPhotoIndex = MutableStateFlow(0)
    val benurSelectedPhotoIndex: StateFlow<Int> = _benurSelectedPhotoIndex.asStateFlow()

    private val _benurVideoProgress = MutableStateFlow<String?>(null)
    val benurVideoProgress: StateFlow<String?> = _benurVideoProgress.asStateFlow()

    private var benurStartMs: Long = 0L

    val isRecording: StateFlow<Boolean> = recorder.isRecording
    val recordedCount: StateFlow<Int> = recorder.recordedCount
    val recordingSeconds: StateFlow<Long> = recorder.elapsedSeconds
    val lastSavedRecording: StateFlow<String?> = recorder.lastSavedPath

    private val _lastTxPayload = MutableStateFlow("-")
    val lastTxPayload: StateFlow<String> = _lastTxPayload.asStateFlow()

    init {
        catalog.activeModelId.value?.let { id ->
            downloadedDetector.loadModel(catalog.getModelFile(id))
            if (downloadedDetector.isEnabled) {
                pretrainedModule.isEnabled = false
            }
            _modules.value = registry.listModules()
        }
        downloadedDetector.allowedClassesLower = catalog.selectedClasses.value
            .map { it.lowercase() }
            .toSet()

        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                delay(_txIntervalMs.value.coerceAtLeast(50L))
                if (_imuStreamEnabled.value) {
                    val payload = imuEngine.reading.value.toEsp32Json()
                    if (sendActivePacket(payload)) {
                        _lastTxPayload.value = payload
                    }
                }
            }
        }
    }

    val backendLabel: String
        get() = when (extractor.activeBackend) {
            EmbeddingExtractor.Backend.TFLITE -> "TFLite (.tflite)"
            EmbeddingExtractor.Backend.BUILTIN_DESCRIPTOR -> "Built-in Descriptor"
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    val btState: StateFlow<BtConnectionState> = _transportMode
        .flatMapLatest { mode ->
            when (mode) {
                BtTransportMode.BLE -> ble.connectionState
                BtTransportMode.SPP -> bluetooth.connectionState
                BtTransportMode.USB_CDC -> usbCdc.connectionState
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, BtConnectionState.Disconnected)

    val pairedDevices: StateFlow<List<PairedDevice>> = bluetooth.pairedDevices
    val bleDevices: StateFlow<List<BleDeviceItem>> = ble.scannedDevices
    val isBleScanning: StateFlow<Boolean> = ble.isScanning
    val usbDevices: StateFlow<List<UsbDeviceItem>> = usbCdc.usbDevices

    @OptIn(ExperimentalCoroutinesApi::class)
    val serialLog: StateFlow<List<String>> = _transportMode
        .flatMapLatest { mode ->
            when (mode) {
                BtTransportMode.BLE -> ble.serialLog
                BtTransportMode.SPP -> bluetooth.serialLog
                BtTransportMode.USB_CDC -> usbCdc.serialLog
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val esp32Telemetry: StateFlow<Esp32Telemetry> = _transportMode
        .flatMapLatest { mode ->
            when (mode) {
                BtTransportMode.BLE -> ble.telemetry
                BtTransportMode.SPP -> bluetooth.telemetry
                BtTransportMode.USB_CDC -> usbCdc.telemetry
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Esp32Telemetry())

    val downloadState: StateFlow<DownloadState> = catalog.downloadState
    val downloadedModelIds: StateFlow<Set<String>> = catalog.downloadedModelIds
    val activeModelId: StateFlow<String?> = catalog.activeModelId
    val openImagesClasses: StateFlow<List<OpenImageClass>> = catalog.openImagesClasses
    val selectedOpenImagesClasses: StateFlow<Set<String>> = catalog.selectedClasses

    private val latestFrame = AtomicReference<VisionFrame?>(null)
    private val isProcessing = AtomicBoolean(false)
    private var lastQrValue: String? = null
    private var lastQrSentMs: Long = 0L

    fun selectTab(tab: AppTab) {
        _activeTab.value = tab
        if (tab == AppTab.IMU || _imuStreamEnabled.value) {
            imuEngine.start()
        } else {
            imuEngine.stop()
        }
        if (tab == AppTab.SETUP) {
            when (_transportMode.value) {
                BtTransportMode.SPP -> bluetooth.refreshPairedDevices()
                BtTransportMode.BLE -> if (ble.scannedDevices.value.isEmpty()) ble.startScan()
                BtTransportMode.USB_CDC -> usbCdc.refreshDevices()
            }
        }
    }

    fun setShowBenurTab(show: Boolean) {
        _showBenurTab.value = show
        prefs.edit().putBoolean("show_benur_tab", show).apply()
        if (!show && _activeTab.value == AppTab.BENUR) {
            _benurIsCounting.value = false
            _activeTab.value = AppTab.DETECT
        }
    }

    fun setImuFilter(type: ImuFilterType) {
        imuEngine.setFilter(type)
    }

    fun toggleImuMirrorX() = imuEngine.toggleMirrorX()
    fun toggleImuMirrorY() = imuEngine.toggleMirrorY()
    fun toggleImuMirrorZ() = imuEngine.toggleMirrorZ()
    fun tareImu() = imuEngine.tare()
    fun resetImuTare() = imuEngine.resetTare()
    fun resetImuFusionCounters() = imuEngine.resetFusionCounters()

    fun setManualDriveMode(manual: Boolean) {
        _manualDriveMode.value = manual
        if (manual) {
            sendManualDriveCmd("STOP")
        }
    }

    fun setDriveType(type: DriveType) {
        _driveType.value = type
        prefs.edit().putString("drive_type", type.name).apply()
        sendManualDriveCmd("STOP")
    }

    fun setHolonomicAnalogMode(analog: Boolean) {
        _holonomicAnalogMode.value = analog
        sendHolonomicVector(0f, 0f, 0f, force = true)
    }

    fun sendManualDriveCmd(cmd: String) {
        val drive = _driveType.value.name
        val payload = """{"m":"ctrl","drive":"$drive","cmd":"$cmd","vx":0.00,"vy":0.00,"w":0.00}"""
        if (sendActivePacket(payload, force = true)) {
            _lastTxPayload.value = payload
        }
    }

    fun sendHolonomicVector(vx: Float, vy: Float, omega: Float, force: Boolean = false) {
        val drive = _driveType.value.name
        val cmd = when {
            omega < -0.2f -> "ROT_L"
            omega > 0.2f -> "ROT_R"
            kotlin.math.abs(vx) < 0.15f && kotlin.math.abs(vy) < 0.15f -> "STOP"
            vy > 0.35f && vx < -0.35f -> "DIAG_FL"
            vy > 0.35f && vx > 0.35f -> "DIAG_FR"
            vy < -0.35f && vx < -0.35f -> "DIAG_BL"
            vy < -0.35f && vx > 0.35f -> "DIAG_BR"
            kotlin.math.abs(vx) > kotlin.math.abs(vy) -> if (vx > 0f) "STRAFE_R" else "STRAFE_L"
            vy > 0f -> "FWD"
            else -> "REV"
        }
        val payload = String.format(
            java.util.Locale.US,
            """{"m":"ctrl","drive":"%s","cmd":"%s","vx":%.2f,"vy":%.2f,"w":%.2f}""",
            drive,
            cmd,
            vx.coerceIn(-1f, 1f),
            vy.coerceIn(-1f, 1f),
            omega.coerceIn(-1f, 1f)
        )
        if (sendActivePacket(payload, force = force)) {
            _lastTxPayload.value = payload
        }
    }

    fun triggerEstop() {
        _autoSendToEsp32.value = false
        _imuStreamEnabled.value = false
        _manualDriveMode.value = true
        val payload = """{"m":"ctrl","cmd":"ESTOP"}"""
        if (sendActivePacket(payload, force = true)) {
            _lastTxPayload.value = payload
        }
    }

    fun setPidKp(kp: Float) { _pidKp.value = kp.coerceIn(0f, 5f) }
    fun setPidKd(kd: Float) { _pidKd.value = kd.coerceIn(0f, 2f) }
    fun setMotorBaseSpeed(spd: Int) { _motorBaseSpeed.value = spd.coerceIn(60, 255) }

    fun setGridEnabled(enabled: Boolean) {
        _gridEnabled.value = enabled
        prefs.edit().putBoolean("grid_enabled", enabled).apply()
    }

    fun setGridDivisions(divisions: Int) {
        val valid = if (divisions in listOf(3, 5, 7)) divisions else 5
        _gridDivisions.value = valid
        prefs.edit().putInt("grid_divisions", valid).apply()
    }

    // --- ESP32 Tuner (Line Follower, Sumo, General) ---
    fun setTunerProfile(profile: TunerProfile) {
        _tunerProfile.value = profile
        _tunerStatus.value = "Profile: ${profile.label}"
    }

    fun updateLfConfig(transform: (LfTunerConfig) -> LfTunerConfig) {
        _lfConfig.value = transform(_lfConfig.value)
    }

    fun applyLfPreset(name: String) {
        _lfConfig.value = when (name) {
            "Smooth" -> LfTunerConfig(kp = 1.6f, ki = 0.02f, kd = 0.50f, basePwm = 130, maxPwm = 190, turnBoost = 20)
            "Fast" -> LfTunerConfig(kp = 3.8f, ki = 0.08f, kd = 1.45f, basePwm = 195, maxPwm = 255, turnBoost = 55)
            else -> LfTunerConfig()
        }
        _tunerStatus.value = "LF Preset: $name"
    }

    fun updateSumoConfig(transform: (SumoTunerConfig) -> SumoTunerConfig) {
        _sumoConfig.value = transform(_sumoConfig.value)
    }

    fun applySumoPreset(name: String) {
        _sumoConfig.value = when (name) {
            "Cautious" -> SumoTunerConfig(searchPwm = 100, attackPwm = 190, reversePwm = 150, opponentDistCm = 30, turnAwayMs = 380, startDelayMs = 5000)
            "Aggressive" -> SumoTunerConfig(searchPwm = 155, attackPwm = 255, reversePwm = 210, opponentDistCm = 45, turnAwayMs = 260, startDelayMs = 5000)
            else -> SumoTunerConfig()
        }
        _tunerStatus.value = "Sumo Preset: $name"
    }

    fun sendTunerToEsp32() {
        val payload = when (_tunerProfile.value) {
            TunerProfile.LF -> {
                val c = _lfConfig.value
                String.format(
                    java.util.Locale.US,
                    """{"m":"tuner","p":"LF","kp":%.2f,"ki":%.2f,"kd":%.2f,"base":%d,"max":%d,"turn":%d,"th":%d,"inv":%d}""",
                    c.kp, c.ki, c.kd, c.basePwm, c.maxPwm, c.turnBoost, c.sensorThreshold, if (c.invertLine) 1 else 0
                )
            }
            TunerProfile.SUMO -> {
                val c = _sumoConfig.value
                String.format(
                    java.util.Locale.US,
                    """{"m":"tuner","p":"SUMO","srch":%d,"atk":%d,"rev":%d,"dist":%d,"edge":%d,"turnMs":%d,"delayMs":%d}""",
                    c.searchPwm, c.attackPwm, c.reversePwm, c.opponentDistCm, c.edgeThreshold, c.turnAwayMs, c.startDelayMs
                )
            }
            TunerProfile.GENERAL -> {
                String.format(
                    java.util.Locale.US,
                    """{"m":"tune","kp":%.2f,"kd":%.2f,"spd":%d,"stepDiv":%d}""",
                    _pidKp.value, _pidKd.value, _motorBaseSpeed.value, _pwmStepPerDiv.value
                )
            }
        }
        val sent = sendActivePacket(payload, force = true)
        if (sent) {
            _lastTxPayload.value = payload
            _tunerStatus.value = "Sent ${_tunerProfile.value.label} tuning"
        } else {
            _tunerStatus.value = "Not connected to ESP32"
        }
    }

    fun sendTunerCommand(cmd: String) {
        val payload = """{"m":"tuner","p":"${_tunerProfile.value.name}","cmd":"$cmd"}"""
        val sent = sendActivePacket(payload, force = true)
        if (sent) {
            _lastTxPayload.value = payload
            _tunerStatus.value = "Command sent: $cmd"
        } else {
            _tunerStatus.value = "Not connected to ESP32"
        }
    }

    fun resetTunerProfile() {
        when (_tunerProfile.value) {
            TunerProfile.LF -> _lfConfig.value = LfTunerConfig()
            TunerProfile.SUMO -> _sumoConfig.value = SumoTunerConfig()
            TunerProfile.GENERAL -> {
                _pidKp.value = 1.2f
                _pidKd.value = 0.25f
                _motorBaseSpeed.value = 160
                _pwmStepPerDiv.value = 25
            }
        }
        _tunerStatus.value = "Reset ${_tunerProfile.value.label} to defaults"
    }

    fun setPwmStepPerDiv(step: Int) {
        val clamped = step.coerceIn(5, 80)
        _pwmStepPerDiv.value = clamped
        prefs.edit().putInt("pwm_step_per_div", clamped).apply()
    }

    fun sendPidTuningToEsp32() {
        val payload = String.format(
            java.util.Locale.US,
            """{"m":"tune","kp":%.2f,"kd":%.2f,"spd":%d,"stepDiv":%d}""",
            _pidKp.value,
            _pidKd.value,
            _motorBaseSpeed.value,
            _pwmStepPerDiv.value
        )
        if (sendActivePacket(payload, force = true)) {
            _lastTxPayload.value = payload
        }
    }

    fun exportTrainedClassesToUri(uri: Uri): Boolean {
        return try {
            val json = classifier.exportJsonString()
            getApplication<Application>().contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            } ?: return false
            true
        } catch (_: Exception) {
            false
        }
    }

    fun importTrainedClassesFromUri(uri: Uri): Int {
        return try {
            val text = getApplication<Application>().contentResolver.openInputStream(uri)
                ?.bufferedReader()
                ?.use { it.readText() } ?: return 0
            val count = classifier.importJsonString(text)
            _trainedClasses.value = classifier.getTrainedClasses()
            count
        } catch (_: Exception) {
            0
        }
    }

    fun setImuStreamEnabled(enabled: Boolean) {
        _imuStreamEnabled.value = enabled
        if (enabled || _activeTab.value == AppTab.IMU) {
            imuEngine.start()
        } else {
            imuEngine.stop()
        }
    }

    fun setTransportMode(mode: BtTransportMode) {
        if (_transportMode.value == mode) return
        bluetooth.disconnect()
        ble.disconnect()
        usbCdc.disconnect()
        _transportMode.value = mode
        when (mode) {
            BtTransportMode.SPP -> bluetooth.refreshPairedDevices()
            BtTransportMode.BLE -> ble.startScan()
            BtTransportMode.USB_CDC -> usbCdc.refreshDevices()
        }
    }

    fun connectBtDevice(address: String) {
        when (_transportMode.value) {
            BtTransportMode.BLE -> ble.connect(address)
            BtTransportMode.SPP -> bluetooth.connect(address)
            BtTransportMode.USB_CDC -> address.toIntOrNull()?.let { usbCdc.connect(it) }
        }
    }

    fun disconnectBt() {
        when (_transportMode.value) {
            BtTransportMode.BLE -> ble.disconnect()
            BtTransportMode.SPP -> bluetooth.disconnect()
            BtTransportMode.USB_CDC -> usbCdc.disconnect()
        }
    }

    private fun sendActivePacket(payload: String, force: Boolean = false): Boolean {
        return when (_transportMode.value) {
            BtTransportMode.BLE -> ble.sendPacket(payload, force)
            BtTransportMode.SPP -> bluetooth.sendPacket(payload, force)
            BtTransportMode.USB_CDC -> usbCdc.sendPacket(payload, force)
        }
    }

    fun onFrame(bitmap: Bitmap) {
        val frame = VisionFrame(bitmap)
        latestFrame.set(frame)

        if (_activeTab.value == AppTab.BENUR) {
            processBenurFrame(bitmap)
            return
        }

        if (_activeTab.value != AppTab.DETECT) {
            _detections.value = emptyList()
            return
        }

        if (!isProcessing.compareAndSet(false, true)) return
        try {
            val start = System.currentTimeMillis()
            val rawResults = registry.processFrame(frame)
            val tracked = if (_trackingEnabled.value) tracker.update(rawResults) else rawResults
            val results = applyGridAndMotorSpeed(tracked)
            _latencyMs.value = System.currentTimeMillis() - start
            _detections.value = results
            recorder.record(results)

            if (_autoSendToEsp32.value && !_manualDriveMode.value && results.isNotEmpty()) {
                val qr = results.firstOrNull { it.moduleId == "qr" }
                if (qr != null) {
                    val qrVal = qr.extraValue ?: qr.label
                    val now = System.currentTimeMillis()
                    if (qrVal != lastQrValue || (now - lastQrSentMs) >= _txIntervalMs.value) {
                        val payload = qr.toEsp32Json()
                        if (sendActivePacket(payload, force = true)) {
                            lastQrValue = qrVal
                            lastQrSentMs = now
                            _lastTxPayload.value = payload
                        }
                    }
                } else {
                    val payload = results.first().toEsp32Json()
                    if (sendActivePacket(payload)) {
                        _lastTxPayload.value = payload
                    }
                }
            }
        } finally {
            isProcessing.set(false)
        }
    }

    private fun applyGridAndMotorSpeed(list: List<DetectionResult>): List<DetectionResult> {
        val divs = _gridDivisions.value
        val centerIdx = divs / 2
        val base = _motorBaseSpeed.value
        val step = _pwmStepPerDiv.value

        return list.map { det ->
            val box = det.box ?: return@map det
            val col = (box.centerX * divs).toInt().coerceIn(0, divs - 1)
            val row = (box.centerY * divs).toInt().coerceIn(0, divs - 1)
            val divOffset = col - centerIdx
            val delta = kotlin.math.abs(divOffset) * step

            val (pL, pR) = when {
                det.moveCommand == "STOP" -> 0 to 0
                divOffset < 0 -> (base - delta).coerceIn(0, 255) to (base + delta).coerceIn(0, 255)
                divOffset > 0 -> (base + delta).coerceIn(0, 255) to (base - delta).coerceIn(0, 255)
                else -> base to base
            }

            det.copy(
                gridCol = col,
                gridRow = row,
                divOffsetX = divOffset,
                pwmLeft = pL,
                pwmRight = pR
            )
        }
    }

    fun captureTrainingSample(label: String): Boolean {
        val clean = label.trim()
        val frame = latestFrame.get() ?: return false
        if (clean.isEmpty()) return false
        objectModule.captureTrainingSample(frame, clean)
        _trainedClasses.value = classifier.getTrainedClasses()
        return true
    }

    private fun cropCenterRoi(bitmap: Bitmap): Bitmap {
        val roi = CustomObjectModule.CENTER_ROI_RECT
        val w = bitmap.width
        val h = bitmap.height
        val left = (w * roi.left).toInt().coerceIn(0, w - 1)
        val top = (h * roi.top).toInt().coerceIn(0, h - 1)
        val cropW = (w * (roi.right - roi.left)).toInt().coerceIn(1, w - left)
        val cropH = (h * (roi.bottom - roi.top)).toInt().coerceIn(1, h - top)
        return Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
    }

    fun suggestLabelsForCurrentFrame(onResult: (Int) -> Unit = {}) {
        val frame = latestFrame.get() ?: run {
            onResult(0)
            return
        }
        val crop = cropCenterRoi(frame.bitmap)
        val image = InputImage.fromBitmap(crop, 0)
        trainLabeler.process(image)
            .addOnSuccessListener { labels ->
                val names = labels.take(5).map { it.text.lowercase().replace(' ', '_') }
                _trainSuggestions.value = names
                onResult(names.size)
            }
            .addOnFailureListener {
                onResult(0)
            }
    }

    fun exportSnapshotForGoogleLens(context: Context): Uri? {
        val frame = latestFrame.get() ?: return null
        return try {
            val crop = cropCenterRoi(frame.bitmap)
            val lensDir = File(context.cacheDir, "lens").apply { mkdirs() }
            val file = File(lensDir, "lens_query.jpg")
            FileOutputStream(file).use { out ->
                crop.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (_: Exception) {
            null
        }
    }

    fun removeTrainedClass(label: String) {
        classifier.removeClass(label)
        _trainedClasses.value = classifier.getTrainedClasses()
    }

    fun clearTrainedClasses() {
        classifier.clearAll()
        _trainedClasses.value = emptyList()
    }

    fun setModuleEnabled(moduleId: String, enabled: Boolean) {
        registry.setModuleEnabled(moduleId, enabled)
        _modules.value = registry.listModules()
    }

    fun setConfidenceThreshold(value: Float) {
        val clamped = value.coerceIn(0.40f, 0.98f)
        objectModule.confidenceThreshold = clamped
        _confidenceThreshold.value = clamped
    }

    fun setTxIntervalMs(intervalMs: Long) {
        val clamped = intervalMs.coerceIn(50L, 2000L)
        bluetooth.minSendIntervalMs = clamped
        ble.minSendIntervalMs = clamped
        usbCdc.minSendIntervalMs = clamped
        _txIntervalMs.value = clamped
    }

    fun setAutoSendToEsp32(enabled: Boolean) {
        _autoSendToEsp32.value = enabled
    }

    fun setTrackingEnabled(enabled: Boolean) {
        _trackingEnabled.value = enabled
        if (!enabled) tracker.reset()
    }

    fun toggleCamera() {
        _useFrontCamera.value = !_useFrontCamera.value
        tracker.reset()
    }

    fun toggleRecording() {
        if (recorder.isRecording.value) {
            recorder.stop()
        } else {
            recorder.start()
        }
    }

    fun sendManualTestPacket() {
        val testJson = """{"m":"ping","v":"ok"}"""
        if (sendActivePacket(testJson, force = true)) {
            _lastTxPayload.value = testJson
        }
    }

    fun downloadModel(model: DownloadableModel) {
        catalog.downloadModel(model) { file ->
            downloadedDetector.loadModel(file)
            if (downloadedDetector.isEnabled) {
                pretrainedModule.isEnabled = false
            }
            _modules.value = registry.listModules()
        }
    }

    fun activateModel(modelId: String) {
        catalog.setActiveModel(modelId)
        downloadedDetector.loadModel(catalog.getModelFile(modelId))
        if (downloadedDetector.isEnabled) {
            pretrainedModule.isEnabled = false
        }
        _modules.value = registry.listModules()
    }

    fun deleteModel(modelId: String) {
        if (catalog.activeModelId.value == modelId) {
            downloadedDetector.loadModel(null)
            downloadedDetector.isEnabled = false
        }
        catalog.deleteModel(modelId)
        _modules.value = registry.listModules()
    }

    fun fetchOpenImagesCatalog() {
        catalog.fetchOpenImagesCatalog()
    }

    fun toggleOpenImagesClass(className: String) {
        catalog.toggleClassSelection(className)
        downloadedDetector.allowedClassesLower = catalog.selectedClasses.value
            .map { it.lowercase() }
            .toSet()

        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                delay(_txIntervalMs.value.coerceAtLeast(50L))
                if (_imuStreamEnabled.value) {
                    val payload = imuEngine.reading.value.toEsp32Json()
                    if (sendActivePacket(payload)) {
                        _lastTxPayload.value = payload
                    }
                }
            }
        }
    }

    fun clearOpenImagesSelection() {
        catalog.clearSelectedClasses()
        downloadedDetector.allowedClassesLower = emptySet()
    }

    private fun processBenurFrame(bitmap: Bitmap) {
        if (!_benurIsCounting.value) return
        if (!isProcessing.compareAndSet(false, true)) return
        try {
            val start = System.currentTimeMillis()
            val raw = benurEngine.detect(bitmap, _benurSensitivity.value)
            val tracked = benurTracker.update(raw)
            _latencyMs.value = System.currentTimeMillis() - start
            _benurDetections.value = tracked
            val count = tracked.size
            _benurLiveCount.value = count
            val totalTracked = maxOf(_benurPeakCount.value, benurTracker.totalConfirmedCount, count)
            _benurPeakCount.value = totalTracked

            val target = _benurTargetCount.value
            if (target > 0 && totalTracked >= target) {
                stopBenurCounting(reachedTarget = true)
            }
        } finally {
            isProcessing.set(false)
        }
    }

    fun startBenurCounting() {
        _benurCompletedSummary.value = null
        _benurLiveCount.value = 0
        _benurPeakCount.value = 0
        _benurDetections.value = emptyList()
        benurTracker.reset()
        benurStartMs = System.currentTimeMillis()
        _benurIsCounting.value = true
    }

    fun stopBenurCounting(reachedTarget: Boolean = false) {
        if (!_benurIsCounting.value) return
        _benurIsCounting.value = false
        val durationSec = ((System.currentTimeMillis() - benurStartMs) / 1000L).coerceAtLeast(0L)
        val finalCount = _benurLiveCount.value
        val peak = _benurPeakCount.value
        _benurCompletedSummary.value = BenurCompletionSummary(
            finalCount = finalCount,
            peakCount = peak,
            durationSec = durationSec,
            reachedTarget = reachedTarget
        )
        val payload = """{"m":"benur","l":"done","v":"$finalCount","peak":$peak}"""
        if (sendActivePacket(payload, force = true)) {
            _lastTxPayload.value = payload
        }
    }

    fun dismissBenurAlert() {
        _benurCompletedSummary.value = null
    }

    fun setBenurSensitivity(value: Float) {
        _benurSensitivity.value = value.coerceIn(0.15f, 0.90f)
    }

    fun setBenurTargetCount(target: Int) {
        _benurTargetCount.value = target.coerceAtLeast(0)
    }

    fun importBenurTfliteModel(uri: Uri): Boolean {
        val ok = benurEngine.importModelFromUri(uri)
        _benurBackendName.value = benurBackendText()
        return ok
    }

    fun countBenurFromMediaUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val resolver = getApplication<Application>().contentResolver
        val firstType = resolver.getType(uris.first()).orEmpty()
        if (firstType.startsWith("video/") || uris.first().toString().contains("video")) {
            countBenurFromVideoUri(uris.first())
        } else {
            countBenurFromImageUris(uris)
        }
    }

    fun countBenurFromVideoUri(uri: Uri) {
        _benurIsCounting.value = false
        _benurCompletedSummary.value = null
        _benurVideoProgress.value = "Reading video..."

        viewModelScope.launch(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            val retriever = MediaMetadataRetriever()
            val sampled = mutableListOf<UploadedBenurPhoto>()
            val videoTracker = BenurTracker()

            try {
                retriever.setDataSource(getApplication(), uri)
                val durationMs = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION
                )?.toLongOrNull() ?: 0L

                val maxSamples = 60
                val stepMs = if (durationMs > 0L) {
                    (durationMs / maxSamples).coerceAtLeast(150L)
                } else {
                    200L
                }
                val totalSteps = if (durationMs > 0L) {
                    ((durationMs / stepMs).toInt() + 1).coerceIn(1, maxSamples)
                } else {
                    15
                }

                val sensitivity = _benurSensitivity.value
                var tMs = 0L
                for (i in 0 until totalSteps) {
                    _benurVideoProgress.value = "Tracking frame ${i + 1}/$totalSteps..."
                    val rawFrame = retriever.getFrameAtTime(
                        tMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    ) ?: break
                    val scaled = scaleBitmapIfNeeded(rawFrame, maxDim = 960)
                    val rawDets = benurEngine.detect(scaled, sensitivity)
                    val trackedDets = videoTracker.update(rawDets)
                    sampled.add(
                        UploadedBenurPhoto(
                            name = String.format(java.util.Locale.US, "%.1fs", tMs / 1000f),
                            bitmap = scaled,
                            detections = trackedDets
                        )
                    )
                    tMs += stepMs
                    if (durationMs > 0L && tMs > durationMs) break
                }
            } catch (_: Exception) {
            } finally {
                try {
                    retriever.release()
                } catch (_: Exception) {
                }
            }

            _benurVideoProgress.value = null
            if (sampled.isEmpty()) return@launch

            val peakIdx = sampled.indices.maxByOrNull { sampled[it].detections.size } ?: 0
            val peakFrameCount = sampled[peakIdx].detections.size
            val totalUniqueTracked = maxOf(peakFrameCount, videoTracker.totalConfirmedCount)
            val durationSec = ((System.currentTimeMillis() - start) / 1000L).coerceAtLeast(0L)

            _benurUploadedPhotos.value = sampled
            _benurSelectedPhotoIndex.value = peakIdx
            _benurLiveCount.value = peakFrameCount
            _benurPeakCount.value = totalUniqueTracked
            _benurDetections.value = sampled[peakIdx].detections
            _benurCompletedSummary.value = BenurCompletionSummary(
                finalCount = totalUniqueTracked,
                peakCount = peakFrameCount,
                durationSec = durationSec,
                reachedTarget = false
            )

            val payload = """{"m":"benur","l":"video_track","v":"$totalUniqueTracked","peak":$peakFrameCount}"""
            if (sendActivePacket(payload, force = true)) {
                _lastTxPayload.value = payload
            }
        }
    }

    private fun scaleBitmapIfNeeded(src: Bitmap, maxDim: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxDim) return src
        val ratio = maxDim.toFloat() / longest.toFloat()
        val w = (src.width * ratio).toInt().coerceAtLeast(1)
        val h = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    fun countBenurFromImageUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _benurIsCounting.value = false
        _benurCompletedSummary.value = null

        viewModelScope.launch(Dispatchers.IO) {
            val start = System.currentTimeMillis()
            val resolver = getApplication<Application>().contentResolver
            val sensitivity = _benurSensitivity.value
            val processed = mutableListOf<UploadedBenurPhoto>()

            for ((idx, uri) in uris.withIndex()) {
                val bmp = decodeScaledBitmap(resolver, uri, maxDim = 1024) ?: continue
                val dets = benurEngine.detect(bmp, sensitivity)
                val fileName = queryDisplayName(resolver, uri) ?: "Foto ${idx + 1}"
                processed.add(UploadedBenurPhoto(fileName, bmp, dets))
            }

            if (processed.isEmpty()) return@launch

            val totalCount = processed.sumOf { it.detections.size }
            val peakSingle = processed.maxOf { it.detections.size }
            val durationSec = ((System.currentTimeMillis() - start) / 1000L).coerceAtLeast(0L)

            _benurUploadedPhotos.value = processed
            _benurSelectedPhotoIndex.value = 0
            _benurLiveCount.value = processed.first().detections.size
            _benurPeakCount.value = totalCount
            _benurDetections.value = processed.first().detections
            _benurCompletedSummary.value = BenurCompletionSummary(
                finalCount = totalCount,
                peakCount = peakSingle,
                durationSec = durationSec,
                reachedTarget = false
               )

            val payload = """{"m":"benur","l":"batch","v":"$totalCount","files":${processed.size}}"""
            if (sendActivePacket(payload, force = true)) {
                _lastTxPayload.value = payload
            }
        }
    }

    fun selectUploadedBenurPhoto(index: Int) {
        val list = _benurUploadedPhotos.value
        if (index !in list.indices) return
        _benurSelectedPhotoIndex.value = index
        val selected = list[index]
        _benurLiveCount.value = selected.detections.size
        _benurDetections.value = selected.detections
    }

    fun clearUploadedBenurPhotos() {
        _benurUploadedPhotos.value = emptyList()
        _benurSelectedPhotoIndex.value = 0
        _benurVideoProgress.value = null
        _benurLiveCount.value = 0
        _benurPeakCount.value = 0
        _benurDetections.value = emptyList()
        _benurCompletedSummary.value = null
    }

    private fun decodeScaledBitmap(
        resolver: android.content.ContentResolver,
        uri: Uri,
        maxDim: Int
    ): Bitmap? {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            val longest = maxOf(opts.outWidth, opts.outHeight).coerceAtLeast(1)
            var sample = 1
            while (longest / sample > maxDim) sample *= 2

            val loadOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, loadOpts) }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun benurBackendText(): String {
        return when (benurEngine.activeBackend) {
            BenurCounterEngine.Backend.TFLITE_ROBOFLOW -> "TFLite (Roboflow)"
            BenurCounterEngine.Backend.BUILTIN_CV -> "Built-in CV Counter"
        }
    }

    override fun onCleared() {
        super.onCleared()
        recorder.stop()
        imuEngine.stop()
        benurEngine.close()
        registry.closeAll()
        trainLabeler.close()
        extractor.close()
        bluetooth.disconnect()
        ble.disconnect()
        usbCdc.close()
    }
}
