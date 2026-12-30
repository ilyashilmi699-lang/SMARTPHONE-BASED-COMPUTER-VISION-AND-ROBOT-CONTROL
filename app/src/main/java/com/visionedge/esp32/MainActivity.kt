package com.visionedge.esp32

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.visionedge.esp32.ui.VisionEdgeApp
import com.visionedge.esp32.ui.theme.VisionEdgeTheme

class MainActivity : ComponentActivity() {

    private val viewModel: VisionViewModel by viewModels()
    private var hasCameraPermission by mutableStateOf(value = false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        updatePermissionState()
        viewModel.bluetooth.refreshPairedDevices()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        updatePermissionState()
        requestRequiredPermissions()

        setContent {
            VisionEdgeTheme {
                VisionEdgeApp(
                    viewModel = viewModel,
                    hasCameraPermission = hasCameraPermission,
                    onRequestPermissions = ::requestRequiredPermissions,
                )
            }
        }
    }

    private fun updatePermissionState() {
        hasCameraPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun getRequiredPermissions(): Array<String> {
        return buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }.toTypedArray()
    }

    private fun requestRequiredPermissions() {
        val missingPermissions = getRequiredPermissions().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missingPermissions.isNotEmpty()) {
            permissionLauncher.launch(missingPermissions.toTypedArray())
        } else {
            updatePermissionState()
            viewModel.bluetooth.refreshPairedDevices()
        }
    }
}
