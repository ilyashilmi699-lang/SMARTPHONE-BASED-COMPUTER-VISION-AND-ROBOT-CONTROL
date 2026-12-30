package com.visionedge.esp32.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

data class BleDeviceItem(
    val name: String,
    val address: String,
    val rssi: Int
)

/**
 * BLE Nordic UART Service (NUS) client for ESP32-S3 / ESP32-C3.
 */
class BluetoothBleManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    private var scanJob: Job? = null
    private var lastSendMs: Long = 0L

    @Volatile
    var minSendIntervalMs: Long = 200L

    private val _connectionState = MutableStateFlow<BtConnectionState>(BtConnectionState.Disconnected)
    val connectionState: StateFlow<BtConnectionState> = _connectionState.asStateFlow()

    private val _scannedDevices = MutableStateFlow<List<BleDeviceItem>>(emptyList())
    val scannedDevices: StateFlow<List<BleDeviceItem>> = _scannedDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _serialLog = MutableStateFlow<List<String>>(emptyList())
    val serialLog: StateFlow<List<String>> = _serialLog.asStateFlow()

    private val _telemetry = MutableStateFlow(Esp32Telemetry())
    val telemetry: StateFlow<Esp32Telemetry> = _telemetry.asStateFlow()

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: return
            val item = BleDeviceItem(name = name, address = dev.address, rssi = result.rssi)
            val list = _scannedDevices.value.toMutableList()
            val idx = list.indexOfFirst { it.address == item.address }
            if (idx >= 0) list[idx] = item else list.add(item)
            _scannedDevices.value = list.sortedByDescending { it.rssi }
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null || adapter?.isEnabled != true) {
            appendLog("BLE_ERR: Bluetooth disabled")
            return
        }
        stopScan()
        _scannedDevices.value = emptyList()
        _isScanning.value = true

        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            scanner.startScan(null, settings, scanCallback)
            scanJob = scope.launch {
                delay(8000)
                stopScan()
            }
        } catch (e: SecurityException) {
            _isScanning.value = false
            appendLog("BLE_PERM_ERR: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (_isScanning.value) {
            try {
                adapter?.bluetoothLeScanner?.stopScan(scanCallback)
            } catch (_: Exception) {
            }
            _isScanning.value = false
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        val btAdapter = adapter ?: run {
            _connectionState.value = BtConnectionState.Error("Bluetooth unavailable")
            return
        }
        stopScan()
        disconnect()

        try {
            val device = btAdapter.getRemoteDevice(address)
            val name = device.name ?: address
            _connectionState.value = BtConnectionState.Connecting(name)

            gatt = device.connectGatt(context, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                    try {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            appendLog("BLE_LINK: $name")
                            g.requestMtu(247)
                            g.discoverServices()
                        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                            appendLog("BLE_DOWN")
                            rxChar = null
                            _connectionState.value = BtConnectionState.Disconnected
                            g.close()
                        }
                    } catch (e: SecurityException) {
                        _connectionState.value = BtConnectionState.Error("BLE permission error")
                        appendLog("BLE_PERM_ERR: ${e.message}")
                    }
                }

                override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                    try {
                        if (status != BluetoothGatt.GATT_SUCCESS) {
                            _connectionState.value = BtConnectionState.Error("GATT $status")
                            return
                        }
                        val service = g.getService(NUS_SERVICE_UUID)
                        val rx = service?.getCharacteristic(NUS_RX_UUID)
                        val tx = service?.getCharacteristic(NUS_TX_UUID)
                        if (service == null || rx == null) {
                            _connectionState.value = BtConnectionState.Error("NUS service not found")
                            return
                        }
                        rxChar = rx

                        if (tx != null) {
                            g.setCharacteristicNotification(tx, true)
                            val cccd = tx.getDescriptor(CCCD_UUID)
                            if (cccd != null) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                                } else {
                                    @Suppress("DEPRECATION")
                                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                    @Suppress("DEPRECATION")
                                    g.writeDescriptor(cccd)
                                }
                            }
                        }
                        _connectionState.value = BtConnectionState.Connected(name, address)
                    } catch (e: SecurityException) {
                        _connectionState.value = BtConnectionState.Error("BLE permission error")
                        appendLog("BLE_PERM_ERR: ${e.message}")
                    }
                }

                @Deprecated("Deprecated in API 33")
                override fun onCharacteristicChanged(
                    g: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic
                ) {
                    if (characteristic.uuid == NUS_TX_UUID) {
                        @Suppress("DEPRECATION")
                        val msg = characteristic.value?.toString(Charsets.UTF_8)?.trim()
                        if (!msg.isNullOrBlank()) {
                            _telemetry.value = parseEsp32TelemetryLine(msg, _telemetry.value)
                            appendLog("RX: $msg")
                        }
                    }
                }

                override fun onCharacteristicChanged(
                    g: BluetoothGatt,
                    characteristic: BluetoothGattCharacteristic,
                    value: ByteArray
                ) {
                    if (characteristic.uuid == NUS_TX_UUID) {
                        val msg = value.toString(Charsets.UTF_8).trim()
                        if (msg.isNotBlank()) {
                            _telemetry.value = parseEsp32TelemetryLine(msg, _telemetry.value)
                            appendLog("RX: $msg")
                        }
                    }
                }
            }, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            _connectionState.value = BtConnectionState.Error(e.message ?: "BLE connect failed")
        }
    }

    @SuppressLint("MissingPermission")
    fun sendPacket(payload: String, force: Boolean = false): Boolean {
        val currentGatt = gatt ?: return false
        val char = rxChar ?: return false
        if (_connectionState.value !is BtConnectionState.Connected) return false

        val now = System.currentTimeMillis()
        if (!force && (now - lastSendMs) < minSendIntervalMs) return false
        lastSendMs = now

        val line = if (payload.endsWith("\n")) payload else "$payload\n"
        val bytes = line.toByteArray(Charsets.UTF_8)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                currentGatt.writeCharacteristic(
                    char,
                    bytes,
                    BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                )
            } else {
                @Suppress("DEPRECATION")
                char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                @Suppress("DEPRECATION")
                char.value = bytes
                @Suppress("DEPRECATION")
                currentGatt.writeCharacteristic(char)
            }
            appendLog("TX: ${line.trim()}")
            true
        } catch (e: Exception) {
            appendLog("BLE_TX_ERR: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        stopScan()
        rxChar = null
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: Exception) {
        }
        gatt = null
        if (_connectionState.value !is BtConnectionState.Disconnected) {
            _connectionState.value = BtConnectionState.Disconnected
        }
    }

    private fun appendLog(entry: String) {
        _serialLog.value = (_serialLog.value + entry).takeLast(24)
    }

    companion object {
        val NUS_SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        val NUS_TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
