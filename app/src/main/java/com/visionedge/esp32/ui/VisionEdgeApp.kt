package com.visionedge.esp32.ui

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visionedge.esp32.AppTab
import com.visionedge.esp32.BtTransportMode
import com.visionedge.esp32.DriveType
import com.visionedge.esp32.TunerProfile
import com.visionedge.esp32.VisionViewModel
import com.visionedge.esp32.bluetooth.BtConnectionState
import com.visionedge.esp32.core.DetectionResult
import com.visionedge.esp32.imu.ImuFilterType
import com.visionedge.esp32.ml.DownloadState
import com.visionedge.esp32.ml.ModelCatalogManager
import com.visionedge.esp32.modules.CustomObjectModule
import com.visionedge.esp32.ui.theme.MinimalColors
import java.util.Locale

@Composable
fun VisionEdgeApp(
    viewModel: VisionViewModel,
    hasCameraPermission: Boolean,
    onRequestPermissions: () -> Unit
) {
    val activeTab by viewModel.activeTab.collectAsState()
    val btState by viewModel.btState.collectAsState()
    val latencyMs by viewModel.latencyMs.collectAsState()
    val showBenurTab by viewModel.showBenurTab.collectAsState()

    Scaffold(
        containerColor = MinimalColors.Background,
        topBar = {
            StatusHeader(
                btState = btState,
                latencyMs = latencyMs,
                showLatency = activeTab == AppTab.DETECT || activeTab == AppTab.BENUR,
                showCameraSwitch = activeTab == AppTab.DETECT || activeTab == AppTab.TRAIN || activeTab == AppTab.BENUR,
                onToggleCamera = viewModel::toggleCamera,
                onEstop = viewModel::triggerEstop
            )
        },
        bottomBar = {
            MinimalTabBar(
                activeTab = activeTab,
                showBenurTab = showBenurTab,
                onSelect = viewModel::selectTab
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val needsCamera = activeTab == AppTab.DETECT || activeTab == AppTab.TRAIN || activeTab == AppTab.BENUR
            if (!hasCameraPermission && needsCamera) {
                PermissionPrompt(onRequestPermissions = onRequestPermissions)
            } else {
                when (activeTab) {
                    AppTab.DETECT -> DetectScreen(viewModel)
                    AppTab.TRAIN -> TrainScreen(viewModel)
                    AppTab.IMU -> ImuScreen(viewModel)
                    AppTab.TUNER -> Esp32TunerScreen(viewModel)
                    AppTab.BENUR -> BenurCounterScreen(viewModel)
                    AppTab.SETUP -> SetupScreen(viewModel, onRequestPermissions)
                }
            }
        }
    }
}

@Composable
private fun StatusHeader(
    btState: BtConnectionState,
    latencyMs: Long,
    showLatency: Boolean,
    showCameraSwitch: Boolean,
    onToggleCamera: () -> Unit,
    onEstop: () -> Unit
) {
    val (dotColor, btLabel) = when (btState) {
        is BtConnectionState.Connected -> MinimalColors.Success to "BT: ${btState.deviceName}"
        is BtConnectionState.Connecting -> MinimalColors.Accent to "BT: Connecting..."
        is BtConnectionState.Error -> MinimalColors.Danger to "BT: Error"
        BtConnectionState.Disconnected -> MinimalColors.TextMuted to "BT: Disconnected"
    }

    Column(modifier = Modifier.fillMaxWidth().background(MinimalColors.Surface)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(dotColor, CircleShape)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = btLabel,
                    color = MinimalColors.TextPrimary,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (btState is BtConnectionState.Connected) {
                    Text(
                        text = "E-STOP",
                        color = Color.White,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .background(MinimalColors.Danger, RoundedCornerShape(4.dp))
                            .clickable(onClick = onEstop)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                if (showLatency) {
                    Text(
                        text = "${latencyMs} ms",
                        color = MinimalColors.TextMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
                if (showCameraSwitch) {
                    Spacer(modifier = Modifier.width(6.dp))
                    IconButton(
                        onClick = onToggleCamera,
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Cameraswitch,
                            contentDescription = "Switch camera",
                            tint = MinimalColors.TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
    }
}

@Composable
private fun MinimalTabBar(
    activeTab: AppTab,
    showBenurTab: Boolean,
    onSelect: (AppTab) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth().background(MinimalColors.Surface)) {
        HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TabItem(
                label = "Detect",
                icon = Icons.Outlined.CenterFocusStrong,
                selected = activeTab == AppTab.DETECT,
                onClick = { onSelect(AppTab.DETECT) },
                modifier = Modifier.weight(1f)
            )
            TabItem(
                label = "Train",
                icon = Icons.Outlined.AddAPhoto,
                selected = activeTab == AppTab.TRAIN,
                onClick = { onSelect(AppTab.TRAIN) },
                modifier = Modifier.weight(1f)
            )
            TabItem(
                label = "IMU",
                icon = Icons.Outlined.Explore,
                selected = activeTab == AppTab.IMU,
                onClick = { onSelect(AppTab.IMU) },
                modifier = Modifier.weight(1f)
            )
            TabItem(
                label = "Tuner",
                icon = Icons.Outlined.Speed,
                selected = activeTab == AppTab.TUNER,
                onClick = { onSelect(AppTab.TUNER) },
                modifier = Modifier.weight(1f)
            )
            if (showBenurTab) {
                TabItem(
                    label = "Benur",
                    icon = Icons.Outlined.GridView,
                    selected = activeTab == AppTab.BENUR,
                    onClick = { onSelect(AppTab.BENUR) },
                    modifier = Modifier.weight(1f)
                )
            }
            TabItem(
                label = "Setup",
                icon = Icons.Outlined.Tune,
                selected = activeTab == AppTab.SETUP,
                onClick = { onSelect(AppTab.SETUP) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun TabItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tint = if (selected) MinimalColors.TextPrimary else MinimalColors.TextMuted
    Column(
        modifier = modifier
            .fillMaxSize()
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

@Composable
private fun DetectScreen(viewModel: VisionViewModel) {
    val detections by viewModel.detections.collectAsState()
    val lastTx by viewModel.lastTxPayload.collectAsState()
    val useFrontCamera by viewModel.useFrontCamera.collectAsState()
    val isRecording by viewModel.isRecording.collectAsState()
    val recordedCount by viewModel.recordedCount.collectAsState()
    val recordingSeconds by viewModel.recordingSeconds.collectAsState()
    val lastSavedRecording by viewModel.lastSavedRecording.collectAsState()
    val esp32Telemetry by viewModel.esp32Telemetry.collectAsState()
    val manualDrive by viewModel.manualDriveMode.collectAsState()
    val driveType by viewModel.driveType.collectAsState()
    val holonomicAnalog by viewModel.holonomicAnalogMode.collectAsState()
    val gridEnabled by viewModel.gridEnabled.collectAsState()
    val gridDivisions by viewModel.gridDivisions.collectAsState()

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            CameraPreview(
                modifier = Modifier.fillMaxSize(),
                useFrontCamera = useFrontCamera,
                onFrame = viewModel::onFrame
            )
            DetectionOverlay(
                detections = detections,
                showReticle = true,
                gridDivisions = if (gridEnabled) gridDivisions else 0,
                modifier = Modifier.fillMaxSize()
            )

            // Bidirectional Sensor Fusion HUD (Distance + Battery from ESP32-S3)
            if (esp32Telemetry.distanceCm != null || esp32Telemetry.batteryV != null) {
                val distPart = esp32Telemetry.distanceCm?.let { String.format(Locale.US, "DIST: %.1f cm", it) }
                val batPart = esp32Telemetry.batteryV?.let { String.format(Locale.US, "BAT: %.1fV", it) }
                val hudText = listOfNotNull(distPart, batPart).joinToString(" · ")
                Text(
                    text = hudText,
                    color = MinimalColors.Success,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Background.copy(alpha = 0.82f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            // Auto / Manual Drive mode toggle
            Text(
                text = if (manualDrive) "MODE: MANUAL" else "MODE: AUTO",
                color = if (manualDrive) Color(0xFFF59E0B) else MinimalColors.TextPrimary,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .border(
                        1.dp,
                        if (manualDrive) Color(0xFFF59E0B) else MinimalColors.Border,
                        RoundedCornerShape(6.dp)
                    )
                    .background(MinimalColors.Background.copy(alpha = 0.82f), RoundedCornerShape(6.dp))
                    .clickable { viewModel.setManualDriveMode(!manualDrive) }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        // Minimalist Manual Controller (Standard D-Pad OR Omni/Mecanum 2D Cursor)
        if (manualDrive) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MinimalColors.Surface)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)

                // Quick Drive Kinematics Switcher
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Background, RoundedCornerShape(6.dp))
                ) {
                    DriveType.entries.forEach { type ->
                        val selected = driveType == type
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .background(if (selected) MinimalColors.Accent else Color.Transparent)
                                .clickable { viewModel.setDriveType(type) }
                                .padding(vertical = 6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = type.label,
                                color = if (selected) Color.White else MinimalColors.TextMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                if (driveType == DriveType.STANDARD) {
                    val stopStd = { viewModel.sendManualDriveCmd("STOP") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DpadButton("FWD", onRelease = stopStd) { viewModel.sendManualDriveCmd("FWD") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DpadButton("LEFT", onRelease = stopStd) { viewModel.sendManualDriveCmd("LEFT") }
                        DpadButton("STOP", isDanger = true, onRelease = stopStd) { viewModel.sendManualDriveCmd("STOP") }
                        DpadButton("RIGHT", onRelease = stopStd) { viewModel.sendManualDriveCmd("RIGHT") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DpadButton("REV", onRelease = stopStd) { viewModel.sendManualDriveCmd("REV") }
                    }
                } else {
                    // Toggle Analog Cursor vs Buttons for Mecanum & Omni
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                            .background(MinimalColors.Background, RoundedCornerShape(6.dp))
                    ) {
                        listOf(true to "Analog Cursor", false to "Buttons").forEach { (isAnalog, label) ->
                            val selected = holonomicAnalog == isAnalog
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(if (selected) MinimalColors.SurfaceElevated else Color.Transparent)
                                    .clickable { viewModel.setHolonomicAnalogMode(isAnalog) }
                                    .padding(vertical = 5.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) MinimalColors.TextPrimary else MinimalColors.TextMuted,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }

                    if (holonomicAnalog) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HolonomicCursorPad(
                                isMecanum = driveType == DriveType.MECANUM,
                                onVectorChange = { vx, vy ->
                                    viewModel.sendHolonomicVector(vx, vy, 0f)
                                },
                                onRelease = {
                                    viewModel.sendHolonomicVector(0f, 0f, 0f, force = true)
                                }
                            )
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                val stopHolo = { viewModel.sendHolonomicVector(0f, 0f, 0f, force = true) }
                                DpadButton("ROT_L", onRelease = stopHolo) { viewModel.sendHolonomicVector(0f, 0f, -1f, force = true) }
                                DpadButton("STOP", isDanger = true, onRelease = stopHolo) { viewModel.sendHolonomicVector(0f, 0f, 0f, force = true) }
                                DpadButton("ROT_R", onRelease = stopHolo) { viewModel.sendHolonomicVector(0f, 0f, 1f, force = true) }
                            }
                        }
                    } else {
                        HolonomicButtonGrid(
                            onVector = { vx, vy, w ->
                                viewModel.sendHolonomicVector(vx, vy, w, force = true)
                            }
                        )
                    }
                }
            }
        }

        // Minimal telemetry + tracking recorder bar
        Column(modifier = Modifier.fillMaxWidth().background(MinimalColors.Surface)) {
            HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val primary = detections.firstOrNull { it.moduleId == "qr" } ?: detections.firstOrNull()
                val detText = if (primary != null) {
                    val idPrefix = primary.trackingId?.let { "#$it " } ?: ""
                    val v = primary.extraValue?.let { ": $it" } ?: ""
                    val cmdSuffix = primary.moveCommand?.let { " [$it]" } ?: ""
                    val conf = String.format(Locale.US, "%.2f", primary.confidence)
                    "$idPrefix${primary.label}$v ($conf)$cmdSuffix"
                } else {
                    "No detection"
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = detText,
                        color = if (primary != null) MinimalColors.Success else MinimalColors.TextMuted,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subLine = when {
                        isRecording -> String.format(
                            Locale.US,
                            "REC %02d:%02d · %d rows",
                            recordingSeconds / 60,
                            recordingSeconds % 60,
                            recordedCount
                        )
                        lastSavedRecording != null -> "Saved: $lastSavedRecording"
                        primary?.divOffsetX != null && primary.pwmLeft != null && primary.pwmRight != null ->
                            String.format(
                                Locale.US,
                                "DIV:%+d · PWM L:%d R:%d",
                                primary.divOffsetX,
                                primary.pwmLeft,
                                primary.pwmRight
                            )
                        else -> "TX: $lastTx"
                    }
                    Text(
                        text = subLine,
                        color = if (isRecording) MinimalColors.Danger else MinimalColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(10.dp))

                Row(
                    modifier = Modifier
                        .border(
                            1.dp,
                            if (isRecording) MinimalColors.Danger else MinimalColors.Border,
                            RoundedCornerShape(6.dp)
                        )
                        .background(
                            if (isRecording) MinimalColors.Danger.copy(alpha = 0.15f)
                            else MinimalColors.SurfaceElevated,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable { viewModel.toggleRecording() }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(
                                if (isRecording) MinimalColors.Danger else MinimalColors.TextMuted,
                                CircleShape
                            )
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isRecording) "STOP" else "REC",
                        color = if (isRecording) MinimalColors.Danger else MinimalColors.TextPrimary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun HolonomicButtonGrid(
    onVector: (vx: Float, vy: Float, w: Float) -> Unit
) {
    val stop = { onVector(0f, 0f, 0f) }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DpadButton("DIAG_FL", onRelease = stop) { onVector(-0.71f, 0.71f, 0f) }
            DpadButton("FWD", onRelease = stop) { onVector(0f, 1f, 0f) }
            DpadButton("DIAG_FR", onRelease = stop) { onVector(0.71f, 0.71f, 0f) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DpadButton("STRAFE_L", onRelease = stop) { onVector(-1f, 0f, 0f) }
            DpadButton("STOP", isDanger = true, onRelease = stop) { onVector(0f, 0f, 0f) }
            DpadButton("STRAFE_R", onRelease = stop) { onVector(1f, 0f, 0f) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DpadButton("DIAG_BL", onRelease = stop) { onVector(-0.71f, -0.71f, 0f) }
            DpadButton("REV", onRelease = stop) { onVector(0f, -1f, 0f) }
            DpadButton("DIAG_BR", onRelease = stop) { onVector(0.71f, -0.71f, 0f) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DpadButton("ROT_L", onRelease = stop) { onVector(0f, 0f, -1f) }
            DpadButton("ROT_R", onRelease = stop) { onVector(0f, 0f, 1f) }
        }
    }
}

@Composable
private fun HolonomicCursorPad(
    isMecanum: Boolean,
    onVectorChange: (vx: Float, vy: Float) -> Unit,
    onRelease: () -> Unit
) {
    var knobX by remember { mutableStateOf(0f) }
    var knobY by remember { mutableStateOf(0f) }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(144.dp)
                .pointerInput(Unit) {
                    val radius = size.width / 2f
                    detectDragGestures(
                        onDragEnd = {
                            knobX = 0f
                            knobY = 0f
                            onRelease()
                        },
                        onDragCancel = {
                            knobX = 0f
                            knobY = 0f
                            onRelease()
                        }
                    ) { change, dragAmount ->
                        change.consume()
                        val nextX = knobX + dragAmount.x / radius
                        val nextY = knobY + dragAmount.y / radius
                        val mag = kotlin.math.sqrt(nextX * nextX + nextY * nextY)
                        if (mag > 1f) {
                            knobX = nextX / mag
                            knobY = nextY / mag
                        } else {
                            knobX = nextX
                            knobY = nextY
                        }
                        // Screen Y down is negative forward velocity
                        onVectorChange(knobX, -knobY)
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val center = Offset(size.width / 2f, size.height / 2f)

                drawCircle(
                    color = MinimalColors.Background,
                    radius = r,
                    center = center
                )
                drawCircle(
                    color = MinimalColors.Border,
                    radius = r,
                    center = center,
                    style = Stroke(width = 1.5.dp.toPx())
                )
                // Crosshairs
                drawLine(MinimalColors.Border, Offset(center.x - r, center.y), Offset(center.x + r, center.y), 1.dp.toPx())
                drawLine(MinimalColors.Border, Offset(center.x, center.y - r), Offset(center.x, center.y + r), 1.dp.toPx())

                // Diagonal guides for Mecanum 45° strafe/diag
                if (isMecanum) {
                    val d = r * 0.707f
                    drawLine(MinimalColors.Border.copy(alpha = 0.5f), Offset(center.x - d, center.y - d), Offset(center.x + d, center.y + d), 1.dp.toPx())
                    drawLine(MinimalColors.Border.copy(alpha = 0.5f), Offset(center.x - d, center.y + d), Offset(center.x + d, center.y - d), 1.dp.toPx())
                }

                // Active cursor knob
                val knobCenter = Offset(
                    center.x + knobX * (r * 0.72f),
                    center.y + knobY * (r * 0.72f)
                )
                drawLine(MinimalColors.Accent, center, knobCenter, 2.dp.toPx())
                drawCircle(
                    color = MinimalColors.Accent,
                    radius = 14.dp.toPx(),
                    center = knobCenter
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = String.format(Locale.US, "vx:%+.2f vy:%+.2f", knobX, -knobY),
            color = MinimalColors.TextMuted,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun DpadButton(
    label: String,
    isDanger: Boolean = false,
    onRelease: () -> Unit = {},
    onPress: () -> Unit
) {
    var isPressed by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .width(84.dp)
            .border(
                1.dp,
                when {
                    isDanger -> MinimalColors.Danger
                    isPressed -> MinimalColors.Accent
                    else -> MinimalColors.Border
                },
                RoundedCornerShape(6.dp)
            )
            .background(
                when {
                    isDanger && isPressed -> MinimalColors.Danger.copy(alpha = 0.35f)
                    isDanger -> MinimalColors.Danger.copy(alpha = 0.15f)
                    isPressed -> MinimalColors.Accent
                    else -> MinimalColors.SurfaceElevated
                },
                RoundedCornerShape(6.dp)
            )
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        isPressed = true
                        onPress()
                        try {
                            tryAwaitRelease()
                        } finally {
                            isPressed = false
                            onRelease()
                        }
                    }
                )
            }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                isDanger -> MinimalColors.Danger
                isPressed -> Color.White
                else -> MinimalColors.TextPrimary
            },
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun TrainScreen(viewModel: VisionViewModel) {
    val context = LocalContext.current
    val trainedClasses by viewModel.trainedClasses.collectAsState()
    val selectedOpenImages by viewModel.selectedOpenImagesClasses.collectAsState()
    val trainSuggestions by viewModel.trainSuggestions.collectAsState()
    val useFrontCamera by viewModel.useFrontCamera.collectAsState()
    var labelInput by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf("Align object inside frame and capture samples") }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            val ok = viewModel.exportTrainedClassesToUri(uri)
            statusMessage = if (ok) "Exported trained_classes.json" else "Export failed"
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val count = viewModel.importTrainedClassesFromUri(uri)
            statusMessage = if (count > 0) "Imported $count classes" else "No valid classes found"
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            CameraPreview(
                modifier = Modifier.fillMaxSize(),
                useFrontCamera = useFrontCamera,
                onFrame = viewModel::onFrame
            )
            DetectionOverlay(
                detections = emptyList(),
                showReticle = true,
                modifier = Modifier.fillMaxSize()
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MinimalColors.Surface)
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusMessage,
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Import",
                    color = MinimalColors.Accent,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(4.dp))
                        .clickable { importLauncher.launch(arrayOf("application/json", "*/*")) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Export",
                    color = MinimalColors.Success,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(4.dp))
                        .clickable { exportLauncher.launch("trained_classes.json") }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Spacer(modifier = Modifier.height(8.dp))

            // AI-Assisted Labeling row: Auto-Label (on-device ML Kit) + Ask Lens (Google Lens)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        statusMessage = "Analyzing object..."
                        viewModel.suggestLabelsForCurrentFrame { count ->
                            statusMessage = if (count > 0) "Tap a suggested label below" else "No confident label found"
                        }
                    },
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Auto-Label", fontSize = 12.sp, color = MinimalColors.Accent, fontFamily = FontFamily.Monospace)
                }
                OutlinedButton(
                    onClick = {
                        val uri = viewModel.exportSnapshotForGoogleLens(context)
                        if (uri != null) {
                            openSnapshotInGoogleLens(context, uri)
                            statusMessage = "Sent snapshot to Google Lens"
                        } else {
                            statusMessage = "Camera frame not ready"
                        }
                    },
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Ask Lens", fontSize = 12.sp, color = MinimalColors.TextPrimary, fontFamily = FontFamily.Monospace)
                }
            }

            if (trainSuggestions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(trainSuggestions) { suggestion ->
                        Text(
                            text = suggestion,
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .background(MinimalColors.Success, RoundedCornerShape(4.dp))
                                .clickable {
                                    labelInput = suggestion
                                    statusMessage = "Selected '$suggestion' — tap Capture"
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    placeholder = { Text("Object label (e.g. baut_m3)", fontSize = 13.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MinimalColors.Accent,
                        unfocusedBorderColor = MinimalColors.Border,
                        focusedTextColor = MinimalColors.TextPrimary,
                        unfocusedTextColor = MinimalColors.TextPrimary
                    ),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    onClick = {
                        val target = labelInput.trim()
                        if (target.isEmpty()) {
                            statusMessage = "Enter a label name first"
                        } else if (viewModel.captureTrainingSample(target)) {
                            statusMessage = "Captured sample for '$target'"
                        } else {
                            statusMessage = "Camera frame not ready"
                        }
                    },
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MinimalColors.Accent),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text("Capture", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }

            if (selectedOpenImages.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(selectedOpenImages.toList().sorted()) { clsName ->
                        Text(
                            text = "+ $clsName",
                            color = MinimalColors.Accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .border(1.dp, MinimalColors.Border, RoundedCornerShape(4.dp))
                                .clickable { labelInput = clsName }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (trainedClasses.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(trainedClasses, key = { it.label }) { item ->
                        Row(
                            modifier = Modifier
                                .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                                .background(MinimalColors.SurfaceElevated, RoundedCornerShape(6.dp))
                                .clickable { labelInput = item.label }
                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${item.label} (${item.sampleCount})",
                                color = MinimalColors.TextPrimary,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            IconButton(
                                onClick = { viewModel.removeTrainedClass(item.label) },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Remove ${item.label}",
                                    tint = MinimalColors.TextMuted,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BenurCounterScreen(viewModel: VisionViewModel) {
    val context = LocalContext.current
    val useFrontCamera by viewModel.useFrontCamera.collectAsState()
    val isCounting by viewModel.benurIsCounting.collectAsState()
    val liveCount by viewModel.benurLiveCount.collectAsState()
    val peakCount by viewModel.benurPeakCount.collectAsState()
    val detections by viewModel.benurDetections.collectAsState()
    val sensitivity by viewModel.benurSensitivity.collectAsState()
    val targetCount by viewModel.benurTargetCount.collectAsState()
    val completedSummary by viewModel.benurCompletedSummary.collectAsState()
    val backendName by viewModel.benurBackendName.collectAsState()
    val uploadedPhotos by viewModel.benurUploadedPhotos.collectAsState()
    val selectedPhotoIndex by viewModel.benurSelectedPhotoIndex.collectAsState()
    val videoProgress by viewModel.benurVideoProgress.collectAsState()
    var targetInput by remember(targetCount) { mutableStateOf(if (targetCount > 0) targetCount.toString() else "") }
    var importNote by remember { mutableStateOf<String?>(null) }

    val modelPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val ok = viewModel.importBenurTfliteModel(uri)
            importNote = if (ok) "Loaded Roboflow .tflite model" else "Invalid .tflite file"
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.countBenurFromMediaUris(uris)
        }
    }

    // Play sound + haptic vibration when counting completes
    LaunchedEffect(completedSummary) {
        if (completedSummary != null) {
            triggerCompletionAlert(context)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            val activePhoto = uploadedPhotos.getOrNull(selectedPhotoIndex)
            if (activePhoto != null) {
                val ratio = (activePhoto.bitmap.width.toFloat() / activePhoto.bitmap.height.toFloat().coerceAtLeast(1f))
                    .coerceIn(0.4f, 2.5f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(ratio)
                ) {
                    Image(
                        bitmap = activePhoto.bitmap.asImageBitmap(),
                        contentDescription = activePhoto.name,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize()
                    )
                    DetectionOverlay(
                        detections = activePhoto.detections,
                        showReticle = false,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Text(
                    text = "Back to Camera",
                    color = MinimalColors.TextPrimary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(12.dp)
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Background.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                        .clickable { viewModel.clearUploadedBenurPhotos() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            } else {
                CameraPreview(
                    modifier = Modifier.fillMaxSize(),
                    useFrontCamera = useFrontCamera,
                    onFrame = viewModel::onFrame
                )
                DetectionOverlay(
                    detections = if (isCounting) detections else emptyList(),
                    showReticle = false,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Minimalist live counter badge in top-left of preview
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Background.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (uploadedPhotos.isNotEmpty()) "FRAME: $liveCount" else "LIVE: $liveCount",
                    color = if (isCounting || uploadedPhotos.isNotEmpty()) MinimalColors.Success else MinimalColors.TextMuted,
                    fontSize = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "TRACKED: $peakCount",
                    color = MinimalColors.TextPrimary,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MinimalColors.Surface)
                .padding(14.dp)
        ) {
            // Completion alert banner
            completedSummary?.let { summary ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MinimalColors.Success, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Success.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (summary.reachedTarget) {
                                "TARGET TERCAPAI · SELESAI"
                            } else {
                                "PERHITUNGAN SELESAI"
                            },
                            color = MinimalColors.Success,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Final: ${summary.finalCount} benur · Peak: ${summary.peakCount} · ${summary.durationSec}s",
                            color = MinimalColors.TextPrimary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    IconButton(
                        onClick = viewModel::dismissBenurAlert,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = "Dismiss alert",
                            tint = MinimalColors.TextPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Engine: $backendName",
                        color = MinimalColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    videoProgress?.let { prog ->
                        Text(
                            text = prog,
                            color = MinimalColors.Accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    importNote?.let { note ->
                        Text(
                            text = note,
                            color = MinimalColors.Accent,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { mediaPicker.launch(arrayOf("video/*", "image/*")) },
                        enabled = !isCounting && videoProgress == null,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Upload Video", fontSize = 11.sp, color = MinimalColors.Success)
                    }
                    OutlinedButton(
                        onClick = { modelPicker.launch(arrayOf("*/*")) },
                        enabled = !isCounting,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Load .tflite", fontSize = 11.sp, color = MinimalColors.Accent)
                    }
                }
            }

            if (uploadedPhotos.size > 1) {
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(uploadedPhotos.indices.toList()) { idx ->
                        val item = uploadedPhotos[idx]
                        val selected = idx == selectedPhotoIndex
                        Text(
                            text = "${item.name.take(12)} (${item.detections.size})",
                            color = if (selected) Color.White else MinimalColors.TextPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .border(
                                    1.dp,
                                    if (selected) MinimalColors.Accent else MinimalColors.Border,
                                    RoundedCornerShape(4.dp)
                                )
                                .background(
                                    if (selected) MinimalColors.Accent else MinimalColors.SurfaceElevated,
                                    RoundedCornerShape(4.dp)
                                )
                                .clickable { viewModel.selectUploadedBenurPhoto(idx) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = targetInput,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }
                        targetInput = digits
                        viewModel.setBenurTargetCount(digits.toIntOrNull() ?: 0)
                    },
                    enabled = !isCounting,
                    placeholder = { Text("Target (0 = manual)", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MinimalColors.Accent,
                        unfocusedBorderColor = MinimalColors.Border,
                        focusedTextColor = MinimalColors.TextPrimary,
                        unfocusedTextColor = MinimalColors.TextPrimary
                    ),
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    onClick = {
                        if (isCounting) viewModel.stopBenurCounting(reachedTarget = false)
                        else viewModel.startBenurCounting()
                    },
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isCounting) MinimalColors.Danger else MinimalColors.Success
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Text(
                        text = if (isCounting) "STOP" else "START",
                        color = Color.Black,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Sensitivity: ${String.format(Locale.US, "%.2f", sensitivity)}",
                color = MinimalColors.TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )
            Slider(
                value = sensitivity,
                onValueChange = viewModel::setBenurSensitivity,
                valueRange = 0.20f..0.85f,
                colors = SliderDefaults.colors(
                    thumbColor = MinimalColors.Accent,
                    activeTrackColor = MinimalColors.Accent
                )
            )
        }
    }
}

@Suppress("DEPRECATION")
private fun openSnapshotInGoogleLens(context: Context, imageUri: android.net.Uri) {
    val lensIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "image/jpeg"
        putExtra(android.content.Intent.EXTRA_STREAM, imageUri)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        setPackage("com.google.ar.lens")
    }
    try {
        context.startActivity(lensIntent)
    } catch (_: Exception) {
        val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(android.content.Intent.EXTRA_STREAM, imageUri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(android.content.Intent.createChooser(shareIntent, "Open with Google Lens"))
    }
}

@Suppress("DEPRECATION")
private fun triggerCompletionAlert(context: Context) {
    try {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90).apply {
            startTone(ToneGenerator.TONE_PROP_BEEP2, 350)
        }
    } catch (_: Exception) {
    }

    try {
        val pattern = longArrayOf(0, 140, 80, 180)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            vib?.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    } catch (_: Exception) {
    }
}

@Composable
private fun ImuScreen(viewModel: VisionViewModel) {
    val reading by viewModel.imuReading.collectAsState()
    val filterType by viewModel.imuFilterType.collectAsState()
    val mirrorX by viewModel.imuMirrorX.collectAsState()
    val mirrorY by viewModel.imuMirrorY.collectAsState()
    val mirrorZ by viewModel.imuMirrorZ.collectAsState()
    val streamEnabled by viewModel.imuStreamEnabled.collectAsState()
    val lastTx by viewModel.lastTxPayload.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MinimalColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        SectionTitle("9-AXIS IMU ORIENTATION (${filterType.label.uppercase()})")

        // 3 Circular Gauges for X (Roll), Y (Pitch), Z (Yaw)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                .padding(vertical = 18.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            AxisCircleGauge(
                axis = "X",
                subtitle = "ROLL",
                degrees = reading.rollX,
                maxDegrees = 180f,
                accentColor = MinimalColors.Accent,
                modifier = Modifier.weight(1f)
            )
            AxisCircleGauge(
                axis = "Y",
                subtitle = "PITCH",
                degrees = reading.pitchY,
                maxDegrees = 90f,
                accentColor = MinimalColors.Success,
                modifier = Modifier.weight(1f)
            )
            AxisCircleGauge(
                axis = "Z",
                subtitle = "YAW",
                degrees = reading.yawZ,
                maxDegrees = 180f,
                accentColor = Color(0xFFF59E0B),
                modifier = Modifier.weight(1f)
            )
        }

        // 3 Mirror X / Y / Z buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                Triple("Mirror X", mirrorX, viewModel::toggleImuMirrorX),
                Triple("Mirror Y", mirrorY, viewModel::toggleImuMirrorY),
                Triple("Mirror Z", mirrorZ, viewModel::toggleImuMirrorZ)
            ).forEach { (label, active, onClick) ->
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .border(
                            1.dp,
                            if (active) MinimalColors.Accent else MinimalColors.Border,
                            RoundedCornerShape(6.dp)
                        )
                        .background(
                            if (active) MinimalColors.Accent else MinimalColors.Surface,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable(onClick = onClick)
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (active) "$label: ON" else label,
                        color = if (active) Color.White else MinimalColors.TextPrimary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        // Tare / Zero 0° calibration buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = viewModel::tareImu,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Tare (Set 0°)", fontSize = 12.sp, color = MinimalColors.Success)
            }
            OutlinedButton(
                onClick = viewModel::resetImuTare,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Reset 0°", fontSize = 12.sp, color = MinimalColors.TextMuted)
            }
        }

        // Filter selector (Raw, Kalman, Madgwick, Mahony)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("FILTER METHOD")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
            ) {
                ImuFilterType.entries.forEach { type ->
                    val selected = filterType == type
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (selected) MinimalColors.Accent else Color.Transparent)
                            .clickable { viewModel.setImuFilter(type) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = type.label,
                            color = if (selected) Color.White else MinimalColors.TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                }
            }
        }

        // 9-Axis Sensor Readout (Acc, Gyro, Mag)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SectionTitle("9-AXIS RAW VECTORS")
            Spacer(modifier = Modifier.height(2.dp))
            ImuVectorRow("ACC (m/s²)", reading.ax, reading.ay, reading.az)
            HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
            ImuVectorRow("GYR (rad/s)", reading.gx, reading.gy, reading.gz)
            HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
            ImuVectorRow("MAG (µT)", reading.mx, reading.my, reading.mz)
        }

        // Sensor Fusion Telemetry (Activity Meter, Speed, Steps, Tap/Bump, Tilt)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionTitle("SENSOR FUSION TELEMETRY")
                Text(
                    text = "Reset",
                    color = MinimalColors.Accent,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier
                        .clickable(onClick = viewModel::resetImuFusionCounters)
                        .padding(4.dp)
                )
            }

            // Activity Meter + bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ACTIVITY",
                    color = MinimalColors.TextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = reading.activity,
                    color = if (reading.activity == "STILL") MinimalColors.TextMuted else MinimalColors.Success,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .background(MinimalColors.Background, RoundedCornerShape(3.dp))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(reading.activityLevel.coerceIn(0.02f, 1f))
                        .height(6.dp)
                        .background(
                            if (reading.activityLevel > 0.7f) MinimalColors.Danger else MinimalColors.Accent,
                            RoundedCornerShape(3.dp)
                        )
                )
            }

            HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                FusionMetricCell(
                    label = "SPEED",
                    value = String.format(Locale.US, "%.2f m/s", reading.speedMps),
                    sub = String.format(Locale.US, "%.1f km/h", reading.speedMps * 3.6f),
                    modifier = Modifier.weight(1f)
                )
                FusionMetricCell(
                    label = "STEPS",
                    value = "${reading.stepCount}",
                    sub = "cadence",
                    modifier = Modifier.weight(1f)
                )
                val recentTap = (System.currentTimeMillis() - reading.lastTapMs) < 500L
                FusionMetricCell(
                    label = "TAPS / BUMP",
                    value = "${reading.tapCount}",
                    sub = if (recentTap) "TAP!" else "idle",
                    highlight = recentTap,
                    modifier = Modifier.weight(1f)
                )
                FusionMetricCell(
                    label = "TILT (>45°)",
                    value = if (reading.isTilted) "ALERT" else "OK",
                    sub = "stability",
                    highlight = reading.isTilted,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Bluetooth Streaming Control
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Stream IMU to ESP32",
                        color = MinimalColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Send X/Y/Z & sensor vectors over Bluetooth",
                        color = MinimalColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = streamEnabled,
                    onCheckedChange = viewModel::setImuStreamEnabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = MinimalColors.Accent)
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "TX: $lastTx",
                color = MinimalColors.TextMuted,
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun AxisCircleGauge(
    axis: String,
    subtitle: String,
    degrees: Float,
    maxDegrees: Float,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier.size(88.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeW = 4.dp.toPx()
                val inset = strokeW / 2f
                val arcSize = Size(size.width - strokeW, size.height - strokeW)
                val center = Offset(size.width / 2f, size.height / 2f)
                val radius = (size.minDimension - strokeW) / 2f

                // Outer ring
                drawCircle(
                    color = MinimalColors.Border,
                    radius = radius,
                    center = center,
                    style = Stroke(width = strokeW)
                )

                // Sweep arc proportional to angle
                val sweep = ((degrees / maxDegrees).coerceIn(-1f, 1f)) * 180f
                drawArc(
                    color = accentColor,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokeW)
                )

                // Needle line
                val rad = Math.toRadians((degrees - 90f).toDouble())
                val tipX = center.x + (radius * 0.72f) * kotlin.math.cos(rad).toFloat()
                val tipY = center.y + (radius * 0.72f) * kotlin.math.sin(rad).toFloat()
                drawLine(
                    color = accentColor,
                    start = center,
                    end = Offset(tipX, tipY),
                    strokeWidth = 2.dp.toPx()
                )
                drawCircle(
                    color = MinimalColors.TextPrimary,
                    radius = 3.dp.toPx(),
                    center = center
                )
            }
            Text(
                text = axis,
                color = MinimalColors.TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 34.dp)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = String.format(Locale.US, "%+.1f°", degrees),
            color = MinimalColors.TextPrimary,
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = MinimalColors.TextMuted,
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun FusionMetricCell(
    label: String,
    value: String,
    sub: String,
    highlight: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            color = MinimalColors.TextMuted,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = value,
            color = if (highlight) MinimalColors.Danger else MinimalColors.TextPrimary,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = sub,
            color = if (highlight) MinimalColors.Danger else MinimalColors.TextMuted,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun ImuVectorRow(
    label: String,
    x: Float,
    y: Float,
    z: Float
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = MinimalColors.TextMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )
        Text(
            text = String.format(Locale.US, "X:%+.2f  Y:%+.2f  Z:%+.2f", x, y, z),
            color = MinimalColors.TextPrimary,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
private fun Esp32TunerScreen(viewModel: VisionViewModel) {
    val profile by viewModel.tunerProfile.collectAsState()
    val lf by viewModel.lfConfig.collectAsState()
    val sumo by viewModel.sumoConfig.collectAsState()
    val status by viewModel.tunerStatus.collectAsState()
    val pidKp by viewModel.pidKp.collectAsState()
    val pidKd by viewModel.pidKd.collectAsState()
    val motorBaseSpeed by viewModel.motorBaseSpeed.collectAsState()
    val pwmStepPerDiv by viewModel.pwmStepPerDiv.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MinimalColors.Background)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SectionTitle("ESP32 TUNER")

        // Robot Profile Switcher: LF | Sumo | General
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
        ) {
            TunerProfile.entries.forEach { p ->
                val selected = profile == p
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .background(if (selected) MinimalColors.Accent else Color.Transparent)
                        .clickable { viewModel.setTunerProfile(p) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = p.label,
                        color = if (selected) Color.White else MinimalColors.TextMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        // Status line
        Text(
            text = status,
            color = MinimalColors.TextMuted,
            fontSize = 11.sp,
            fontFamily = FontFamily.Monospace
        )

        when (profile) {
            TunerProfile.LF -> {
                // Quick LF Presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Smooth", "Balanced", "Fast").forEach { preset ->
                        OutlinedButton(
                            onClick = { viewModel.applyLfPreset(preset) },
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(preset, fontSize = 11.sp, color = MinimalColors.TextPrimary, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                        .padding(12.dp)
                ) {
                    TunerSlider("Kp", String.format(Locale.US, "%.2f", lf.kp), lf.kp, 0f..10f) { v ->
                        viewModel.updateLfConfig { it.copy(kp = v) }
                    }
                    TunerSlider("Ki", String.format(Locale.US, "%.2f", lf.ki), lf.ki, 0f..2f) { v ->
                        viewModel.updateLfConfig { it.copy(ki = v) }
                    }
                    TunerSlider("Kd", String.format(Locale.US, "%.2f", lf.kd), lf.kd, 0f..5f) { v ->
                        viewModel.updateLfConfig { it.copy(kd = v) }
                    }
                    TunerSlider("Base PWM", "${lf.basePwm}", lf.basePwm.toFloat(), 60f..255f) { v ->
                        viewModel.updateLfConfig { it.copy(basePwm = v.toInt()) }
                    }
                    TunerSlider("Max PWM", "${lf.maxPwm}", lf.maxPwm.toFloat(), 80f..255f) { v ->
                        viewModel.updateLfConfig { it.copy(maxPwm = v.toInt()) }
                    }
                    TunerSlider("Turn Boost", "+${lf.turnBoost}", lf.turnBoost.toFloat(), 0f..100f) { v ->
                        viewModel.updateLfConfig { it.copy(turnBoost = v.toInt()) }
                    }
                    TunerSlider("Line Thresh (ADC)", "${lf.sensorThreshold}", lf.sensorThreshold.toFloat(), 100f..3800f) { v ->
                        viewModel.updateLfConfig { it.copy(sensorThreshold = v.toInt()) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (lf.invertLine) "Line: White on Black" else "Line: Black on White",
                            color = MinimalColors.TextPrimary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Switch(
                            checked = lf.invertLine,
                            onCheckedChange = { inv -> viewModel.updateLfConfig { it.copy(invertLine = inv) } },
                            colors = SwitchDefaults.colors(checkedTrackColor = MinimalColors.Accent)
                        )
                    }
                }
            }

            TunerProfile.SUMO -> {
                // Quick Sumo Presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Cautious", "Standard", "Aggressive").forEach { preset ->
                        OutlinedButton(
                            onClick = { viewModel.applySumoPreset(preset) },
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(preset, fontSize = 11.sp, color = MinimalColors.TextPrimary, fontFamily = FontFamily.Monospace)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                        .padding(12.dp)
                ) {
                    TunerSlider("Search PWM", "${sumo.searchPwm}", sumo.searchPwm.toFloat(), 60f..255f) { v ->
                        viewModel.updateSumoConfig { it.copy(searchPwm = v.toInt()) }
                    }
                    TunerSlider("Attack PWM", "${sumo.attackPwm}", sumo.attackPwm.toFloat(), 100f..255f) { v ->
                        viewModel.updateSumoConfig { it.copy(attackPwm = v.toInt()) }
                    }
                    TunerSlider("Reverse PWM", "${sumo.reversePwm}", sumo.reversePwm.toFloat(), 80f..255f) { v ->
                        viewModel.updateSumoConfig { it.copy(reversePwm = v.toInt()) }
                    }
                    TunerSlider("Opponent Dist", "${sumo.opponentDistCm} cm", sumo.opponentDistCm.toFloat(), 5f..100f) { v ->
                        viewModel.updateSumoConfig { it.copy(opponentDistCm = v.toInt()) }
                    }
                    TunerSlider("Edge Line Thresh", "${sumo.edgeThreshold}", sumo.edgeThreshold.toFloat(), 100f..3800f) { v ->
                        viewModel.updateSumoConfig { it.copy(edgeThreshold = v.toInt()) }
                    }
                    TunerSlider("Turn-Away Time", "${sumo.turnAwayMs} ms", sumo.turnAwayMs.toFloat(), 100f..800f) { v ->
                        viewModel.updateSumoConfig { it.copy(turnAwayMs = v.toInt()) }
                    }
                    TunerSlider("Start Delay", "${sumo.startDelayMs} ms", sumo.startDelayMs.toFloat(), 0f..5000f) { v ->
                        viewModel.updateSumoConfig { it.copy(startDelayMs = v.toInt()) }
                    }
                }
            }

            TunerProfile.GENERAL -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                        .padding(12.dp)
                ) {
                    TunerSlider("Kp", String.format(Locale.US, "%.2f", pidKp), pidKp, 0f..5f) { viewModel.setPidKp(it) }
                    TunerSlider("Kd", String.format(Locale.US, "%.2f", pidKd), pidKd, 0f..2f) { viewModel.setPidKd(it) }
                    TunerSlider("Base PWM", "$motorBaseSpeed", motorBaseSpeed.toFloat(), 60f..255f) { viewModel.setMotorBaseSpeed(it.toInt()) }
                    TunerSlider("Speed Step / Div", "+$pwmStepPerDiv", pwmStepPerDiv.toFloat(), 5f..80f) { viewModel.setPwmStepPerDiv(it.toInt()) }
                }
            }
        }

        // Action buttons
        Button(
            onClick = viewModel::sendTunerToEsp32,
            shape = RoundedCornerShape(6.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MinimalColors.Accent),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Send to ESP32", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = { viewModel.sendTunerCommand("SAVE") },
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Save EEPROM", fontSize = 11.sp, color = MinimalColors.Success, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(
                onClick = { viewModel.sendTunerCommand("LOAD") },
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Load", fontSize = 11.sp, color = MinimalColors.TextPrimary, fontFamily = FontFamily.Monospace)
            }
            OutlinedButton(
                onClick = viewModel::resetTunerProfile,
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("Reset", fontSize = 11.sp, color = MinimalColors.TextMuted, fontFamily = FontFamily.Monospace)
            }
        }
    }
}

@Composable
private fun TunerSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = MinimalColors.TextMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        Text(valueText, color = MinimalColors.TextPrimary, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold)
    }
    Slider(
        value = value,
        onValueChange = onChange,
        valueRange = range,
        colors = SliderDefaults.colors(
            thumbColor = MinimalColors.Accent,
            activeTrackColor = MinimalColors.Accent
        )
    )
}

@Composable
private fun SetupScreen(
    viewModel: VisionViewModel,
    onRequestPermissions: () -> Unit
) {
    val modules by viewModel.modules.collectAsState()
    val transportMode by viewModel.transportMode.collectAsState()
    val pairedDevices by viewModel.pairedDevices.collectAsState()
    val bleDevices by viewModel.bleDevices.collectAsState()
    val isBleScanning by viewModel.isBleScanning.collectAsState()
    val usbDevices by viewModel.usbDevices.collectAsState()
    val btState by viewModel.btState.collectAsState()
    val serialLog by viewModel.serialLog.collectAsState()
    val threshold by viewModel.confidenceThreshold.collectAsState()
    val txInterval by viewModel.txIntervalMs.collectAsState()
    val autoSend by viewModel.autoSendToEsp32.collectAsState()
    val trackingEnabled by viewModel.trackingEnabled.collectAsState()
    val pidKp by viewModel.pidKp.collectAsState()
    val pidKd by viewModel.pidKd.collectAsState()
    val motorBaseSpeed by viewModel.motorBaseSpeed.collectAsState()
    val driveType by viewModel.driveType.collectAsState()
    val gridEnabled by viewModel.gridEnabled.collectAsState()
    val gridDivisions by viewModel.gridDivisions.collectAsState()
    val pwmStepPerDiv by viewModel.pwmStepPerDiv.collectAsState()
    val downloadState by viewModel.downloadState.collectAsState()
    val downloadedModelIds by viewModel.downloadedModelIds.collectAsState()
    val activeModelId by viewModel.activeModelId.collectAsState()
    val openImagesClasses by viewModel.openImagesClasses.collectAsState()
    val selectedOpenImages by viewModel.selectedOpenImagesClasses.collectAsState()
    var classQuery by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MinimalColors.Background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Section: Bluetooth Link (BLE for ESP32-S3 / Classic SPP for ESP32)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionTitle(
                    when (transportMode) {
                        BtTransportMode.BLE -> "BLUETOOTH BLE (ESP32-S3)"
                        BtTransportMode.SPP -> "BLUETOOTH SPP (ESP32)"
                        BtTransportMode.USB_CDC -> "WIRE USB CDC (ESP32-S3 OTG)"
                    }
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (btState is BtConnectionState.Connected) {
                        OutlinedButton(
                            onClick = { viewModel.disconnectBt() },
                            shape = RoundedCornerShape(6.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("Disconnect", fontSize = 12.sp, color = MinimalColors.Danger)
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    IconButton(
                        onClick = {
                            onRequestPermissions()
                            when (transportMode) {
                                BtTransportMode.BLE -> viewModel.ble.startScan()
                                BtTransportMode.SPP -> viewModel.bluetooth.refreshPairedDevices()
                                BtTransportMode.USB_CDC -> viewModel.usbCdc.refreshDevices()
                            }
                        },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "Scan or refresh devices",
                            tint = MinimalColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Minimalist transport mode switch
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
            ) {
                listOf(
                    BtTransportMode.BLE to "BLE (S3)",
                    BtTransportMode.SPP to "Classic SPP",
                    BtTransportMode.USB_CDC to "USB CDC (Wire)"
                ).forEach { (mode, label) ->
                    val selected = transportMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (selected) MinimalColors.Accent else Color.Transparent)
                            .clickable { viewModel.setTransportMode(mode) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.White else MinimalColors.TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (transportMode == BtTransportMode.USB_CDC) {
                if (usbDevices.isEmpty()) {
                    Text(
                        text = "No USB CDC devices found. Connect ESP32-S3 USB-C (OTG) port and tap refresh.",
                        color = MinimalColors.TextMuted,
                        fontSize = 12.sp
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                            .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    ) {
                        usbDevices.forEachIndexed { index, device ->
                            val isConnected = (btState as? BtConnectionState.Connected)?.address == device.deviceId.toString()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isConnected) viewModel.disconnectBt()
                                        else viewModel.connectBtDevice(device.deviceId.toString())
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = device.name,
                                        color = MinimalColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = String.format(Locale.US, "VID:%04X PID:%04X", device.vendorId, device.productId),
                                        color = MinimalColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Text(
                                    text = if (isConnected) "CONNECTED" else "CONNECT",
                                    color = if (isConnected) MinimalColors.Success else MinimalColors.Accent,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            if (index < usbDevices.lastIndex) {
                                HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
                            }
                        }
                    }
                }
            } else if (transportMode == BtTransportMode.BLE) {
                if (isBleScanning) {
                    Text(
                        text = "Scanning BLE devices...",
                        color = MinimalColors.Accent,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (bleDevices.isEmpty()) {
                    Text(
                        text = "No BLE devices found yet. Tap refresh to scan for ESP32S3_VISION.",
                        color = MinimalColors.TextMuted,
                        fontSize = 12.sp
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                            .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    ) {
                        bleDevices.forEachIndexed { index, device ->
                            val isConnected = (btState as? BtConnectionState.Connected)?.address == device.address
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (isConnected) viewModel.disconnectBt()
                                        else viewModel.connectBtDevice(device.address)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        text = device.name,
                                        color = MinimalColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        text = "${device.address} · ${device.rssi} dBm",
                                        color = MinimalColors.TextMuted,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Text(
                                    text = if (isConnected) "CONNECTED" else "CONNECT",
                                    color = if (isConnected) MinimalColors.Success else MinimalColors.Accent,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            if (index < bleDevices.lastIndex) {
                                HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
                            }
                        }
                    }
                }
            } else if (pairedDevices.isEmpty()) {
                Text(
                    text = "No paired devices found. Pair ESP32 in Android Bluetooth settings first.",
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                        .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                ) {
                    pairedDevices.forEachIndexed { index, device ->
                        val isConnected = (btState as? BtConnectionState.Connected)?.address == device.address
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (isConnected) viewModel.disconnectBt()
                                    else viewModel.connectBtDevice(device.address)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = device.name,
                                    color = MinimalColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = device.address,
                                    color = MinimalColors.TextMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Text(
                                text = if (isConnected) "CONNECTED" else "CONNECT",
                                color = if (isConnected) MinimalColors.Success else MinimalColors.Accent,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        if (index < pairedDevices.lastIndex) {
                            HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
                        }
                    }
                }
            }
        }

        // Section: Telemetry Controls
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Auto-send detections to ESP32", color = MinimalColors.TextPrimary, fontSize = 13.sp)
                    Switch(
                        checked = autoSend,
                        onCheckedChange = viewModel::setAutoSendToEsp32,
                        colors = SwitchDefaults.colors(checkedTrackColor = MinimalColors.Accent)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "TX Interval: ${txInterval} ms",
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Slider(
                    value = txInterval.toFloat(),
                    onValueChange = { viewModel.setTxIntervalMs(it.toLong()) },
                    valueRange = 50f..1000f,
                    colors = SliderDefaults.colors(
                        thumbColor = MinimalColors.Accent,
                        activeTrackColor = MinimalColors.Accent
                    )
                )

                OutlinedButton(
                    onClick = viewModel::sendManualTestPacket,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Send Ping Packet", fontSize = 12.sp, color = MinimalColors.TextPrimary)
                }
            }
        }

        // Section: Vision Modules
        item {
            SectionTitle("VISION MODULES (${viewModel.backendLabel})")
            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
            ) {
                modules.forEachIndexed { index, mod ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = mod.name,
                                color = MinimalColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = mod.description,
                                color = MinimalColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                        Switch(
                            checked = mod.isEnabled,
                            onCheckedChange = { enabled -> viewModel.setModuleEnabled(mod.id, enabled) },
                            colors = SwitchDefaults.colors(checkedTrackColor = MinimalColors.Accent)
                        )
                    }
                    if (index < modules.lastIndex) {
                        HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Object Tracking (ID + Smoothing)",
                        color = MinimalColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Assigns persistent #id across frames",
                        color = MinimalColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                Switch(
                    checked = trackingEnabled,
                    onCheckedChange = viewModel::setTrackingEnabled,
                    colors = SwitchDefaults.colors(checkedTrackColor = MinimalColors.Accent)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Match Threshold: ${String.format(Locale.US, "%.2f", threshold)}",
                color = MinimalColors.TextMuted,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
            Slider(
                value = threshold,
                onValueChange = viewModel::setConfidenceThreshold,
                valueRange = 0.50f..0.95f,
                colors = SliderDefaults.colors(
                    thumbColor = MinimalColors.Accent,
                    activeTrackColor = MinimalColors.Accent
                )
            )
        }

        // Section: Live PID & Motor Speed Tuning
        item {
            SectionTitle("DRIVE KINEMATICS & PID TUNING")
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
            ) {
                DriveType.entries.forEach { type ->
                    val selected = driveType == type
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (selected) MinimalColors.Accent else Color.Transparent)
                            .clickable { viewModel.setDriveType(type) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = type.label,
                            color = if (selected) Color.White else MinimalColors.TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    .padding(12.dp)
            ) {
                Text(
                    text = "Kp: ${String.format(Locale.US, "%.2f", pidKp)}",
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Slider(
                    value = pidKp,
                    onValueChange = viewModel::setPidKp,
                    valueRange = 0f..5f,
                    colors = SliderDefaults.colors(thumbColor = MinimalColors.Accent, activeTrackColor = MinimalColors.Accent)
                )
                Text(
                    text = "Kd: ${String.format(Locale.US, "%.2f", pidKd)}",
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Slider(
                    value = pidKd,
                    onValueChange = viewModel::setPidKd,
                    valueRange = 0f..2f,
                    colors = SliderDefaults.colors(thumbColor = MinimalColors.Accent, activeTrackColor = MinimalColors.Accent)
                )
                Text(
                    text = "Base PWM: $motorBaseSpeed / 255",
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Slider(
                    value = motorBaseSpeed.toFloat(),
                    onValueChange = { viewModel.setMotorBaseSpeed(it.toInt()) },
                    valueRange = 60f..255f,
                    colors = SliderDefaults.colors(thumbColor = MinimalColors.Accent, activeTrackColor = MinimalColors.Accent)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Show Camera Grid", color = MinimalColors.TextPrimary, fontSize = 13.sp)
                    Switch(
                        checked = gridEnabled,
                        onCheckedChange = viewModel::setGridEnabled,
                        colors = SwitchDefaults.colors(checkedTrackColor = MinimalColors.Accent)
                    )
                }
                if (gridEnabled) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                            .background(MinimalColors.Background, RoundedCornerShape(6.dp))
                    ) {
                        listOf(3, 5, 7).forEach { divs ->
                            val selected = gridDivisions == divs
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(if (selected) MinimalColors.Accent else Color.Transparent)
                                    .clickable { viewModel.setGridDivisions(divs) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${divs}x$divs Grid",
                                    color = if (selected) Color.White else MinimalColors.TextMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Speed Step / Div: +$pwmStepPerDiv PWM",
                    color = MinimalColors.TextMuted,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace
                )
                Slider(
                    value = pwmStepPerDiv.toFloat(),
                    onValueChange = { viewModel.setPwmStepPerDiv(it.toInt()) },
                    valueRange = 5f..80f,
                    colors = SliderDefaults.colors(thumbColor = MinimalColors.Accent, activeTrackColor = MinimalColors.Accent)
                )
                OutlinedButton(
                    onClick = viewModel::sendPidTuningToEsp32,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Apply PID & Speed to ESP32", fontSize = 12.sp, color = MinimalColors.Accent)
                }
            }
        }

        // Section: Model Downloader & Google Open Images
        item {
            SectionTitle("MODEL DOWNLOADER & OPEN IMAGES")
            Spacer(modifier = Modifier.height(8.dp))

            when (val dl = downloadState) {
                is DownloadState.Downloading -> {
                    Text(
                        text = "Downloading ${dl.itemName} (${dl.progressPercent}%)",
                        color = MinimalColors.Accent,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                is DownloadState.Error -> {
                    Text(
                        text = "Download error: ${dl.message}",
                        color = MinimalColors.Danger,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                DownloadState.Idle -> Unit
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
            ) {
                viewModel.catalog.availableModels.forEachIndexed { index, model ->
                    val isDownloaded = model.id in downloadedModelIds
                    val isActive = model.id == activeModelId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = model.name,
                                color = MinimalColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = model.sizeLabel,
                                color = MinimalColors.TextMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        if (!isDownloaded) {
                            OutlinedButton(
                                onClick = { viewModel.downloadModel(model) },
                                enabled = downloadState !is DownloadState.Downloading,
                                shape = RoundedCornerShape(6.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Download", fontSize = 11.sp, color = MinimalColors.Accent)
                            }
                        } else {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (isActive) "ACTIVE" else "USE",
                                    color = if (isActive) MinimalColors.Success else MinimalColors.Accent,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier
                                        .clickable { viewModel.activateModel(model.id) }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                                IconButton(
                                    onClick = { viewModel.deleteModel(model.id) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "Delete ${model.name}",
                                        tint = MinimalColors.TextMuted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (index < viewModel.catalog.availableModels.lastIndex) {
                        HorizontalDivider(color = MinimalColors.Border, thickness = 1.dp)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    .padding(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (openImagesClasses.isEmpty()) {
                            "Google Open Images (not fetched)"
                        } else {
                            "Open Images: ${openImagesClasses.size} classes (${selectedOpenImages.size} selected)"
                        },
                        color = MinimalColors.TextPrimary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { viewModel.fetchOpenImagesCatalog() },
                        enabled = downloadState !is DownloadState.Downloading,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (openImagesClasses.isEmpty()) "Fetch List" else "Refresh",
                            fontSize = 11.sp,
                            color = MinimalColors.Accent
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Quick Objects (TFLite):",
                    color = MinimalColors.TextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(ModelCatalogManager.TFLITE_QUICK_OBJECTS) { objName ->
                        val isSelected = objName in selectedOpenImages
                        Text(
                            text = objName,
                            color = if (isSelected) Color.White else MinimalColors.TextPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .border(
                                    1.dp,
                                    if (isSelected) MinimalColors.Accent else MinimalColors.Border,
                                    RoundedCornerShape(4.dp)
                                )
                                .background(
                                    if (isSelected) MinimalColors.Accent else MinimalColors.SurfaceElevated,
                                    RoundedCornerShape(4.dp)
                                )
                                .clickable { viewModel.toggleOpenImagesClass(objName) }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }

                if (selectedOpenImages.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Filter: ${selectedOpenImages.take(4).joinToString(", ")}${if (selectedOpenImages.size > 4) "..." else ""}",
                            color = MinimalColors.Success,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Clear",
                            color = MinimalColors.Danger,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .clickable { viewModel.clearOpenImagesSelection() }
                                .padding(4.dp)
                        )
                    }
                }

                if (openImagesClasses.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = classQuery,
                        onValueChange = { classQuery = it },
                        placeholder = { Text("Search Open Images (e.g. Bottle, Person)", fontSize = 12.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MinimalColors.Accent,
                            unfocusedBorderColor = MinimalColors.Border,
                            focusedTextColor = MinimalColors.TextPrimary,
                            unfocusedTextColor = MinimalColors.TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    val filtered = remember(openImagesClasses, classQuery) {
                        val q = classQuery.trim().lowercase()
                        if (q.isEmpty()) openImagesClasses.take(16)
                        else openImagesClasses.filter { it.name.lowercase().contains(q) }.take(20)
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.mid }) { item ->
                            val isSelected = item.name in selectedOpenImages
                            Text(
                                text = item.name,
                                color = if (isSelected) Color.White else MinimalColors.TextPrimary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier
                                    .border(
                                        1.dp,
                                        if (isSelected) MinimalColors.Accent else MinimalColors.Border,
                                        RoundedCornerShape(4.dp)
                                    )
                                    .background(
                                        if (isSelected) MinimalColors.Accent else MinimalColors.SurfaceElevated,
                                        RoundedCornerShape(4.dp)
                                    )
                                    .clickable { viewModel.toggleOpenImagesClass(item.name) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)
                            )
                        }
                    }
                }
            }
        }

        // Section: Serial Log
        item {
            SectionTitle("SERIAL MONITOR")
            Spacer(modifier = Modifier.height(8.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MinimalColors.Border, RoundedCornerShape(6.dp))
                    .background(MinimalColors.Surface, RoundedCornerShape(6.dp))
                    .padding(10.dp)
            ) {
                if (serialLog.isEmpty()) {
                    Text(
                        text = "(no serial traffic yet)",
                        color = MinimalColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                } else {
                    serialLog.takeLast(10).forEach { line ->
                        Text(
                            text = line,
                            color = MinimalColors.TextPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        color = MinimalColors.TextMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        fontFamily = FontFamily.Monospace
    )
}

@Composable
private fun DetectionOverlay(
    detections: List<DetectionResult>,
    showReticle: Boolean,
    gridDivisions: Int = 0,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (gridDivisions >= 3) {
                val cellW = size.width / gridDivisions
                val cellH = size.height / gridDivisions
                val centerIdx = gridDivisions / 2

                // Highlight active grid cell for primary object
                val primary = detections.firstOrNull { it.box != null }
                if (primary?.gridCol != null && primary.gridRow != null) {
                    drawRect(
                        color = MinimalColors.Accent.copy(alpha = 0.20f),
                        topLeft = Offset(primary.gridCol * cellW, primary.gridRow * cellH),
                        size = Size(cellW, cellH)
                    )
                }

                // Draw vertical & horizontal grid lines
                for (i in 1 until gridDivisions) {
                    val isCenterLine = i == centerIdx || i == centerIdx + 1
                    val lineColor = if (isCenterLine) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = 0.16f)
                    drawLine(
                        color = lineColor,
                        start = Offset(i * cellW, 0f),
                        end = Offset(i * cellW, size.height),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawLine(
                        color = lineColor,
                        start = Offset(0f, i * cellH),
                        end = Offset(size.width, i * cellH),
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }

            if (showReticle) {
                val roi = CustomObjectModule.CENTER_ROI_RECT
                drawRect(
                    color = Color.White.copy(alpha = 0.35f),
                    topLeft = Offset(roi.left * size.width, roi.top * size.height),
                    size = Size(
                        (roi.right - roi.left) * size.width,
                        (roi.bottom - roi.top) * size.height
                    ),
                    style = Stroke(width = 1.5.dp.toPx())
                )
            }

            for (det in detections) {
                val box = det.box ?: continue
                val strokeColor = when (det.moduleId) {
                    "qr" -> MinimalColors.Accent
                    "pretrained" -> Color(0xFFF59E0B)
                    else -> MinimalColors.Success
                }
                val leftPx = box.left * size.width
                val topPx = box.top * size.height
                drawRect(
                    color = strokeColor,
                    topLeft = Offset(leftPx, topPx),
                    size = Size(
                        (box.right - box.left) * size.width,
                        (box.bottom - box.top) * size.height
                    ),
                    style = Stroke(width = 2.dp.toPx())
                )

                val tag = if (det.moduleId == "qr" && !det.extraValue.isNullOrBlank()) {
                    "QR: ${det.extraValue}"
                } else if (det.moduleId == "benur") {
                    det.trackingId?.let { "#$it" } ?: "benur"
                } else {
                    val idPrefix = det.trackingId?.let { "#$it " } ?: ""
                    val cmdTag = det.moveCommand?.let { " · $it" } ?: ""
                    "$idPrefix${det.label} ${String.format(Locale.US, "%.2f", det.confidence)}$cmdTag"
                }
                val measured = textMeasurer.measure(
                    text = tag,
                    style = TextStyle(
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                )
                val pad = 4.dp.toPx()
                val labelTop = (topPx - measured.size.height - pad * 2).coerceAtLeast(0f)
                drawRect(
                    color = strokeColor,
                    topLeft = Offset(leftPx, labelTop),
                    size = Size(measured.size.width + pad * 2, measured.size.height + pad * 2)
                )
                drawText(
                    textLayoutResult = measured,
                    topLeft = Offset(leftPx + pad, labelTop + pad)
                )
            }
        }
    }
}

@Composable
private fun PermissionPrompt(onRequestPermissions: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Camera & Bluetooth permissions are required.",
            color = MinimalColors.TextPrimary,
            fontSize = 14.sp
        )
        Spacer(modifier = Modifier.height(12.dp))
        Button(
            onClick = onRequestPermissions,
            shape = RoundedCornerShape(6.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MinimalColors.Accent)
        ) {
            Text("Grant Permissions", fontSize = 13.sp)
        }
    }
}
