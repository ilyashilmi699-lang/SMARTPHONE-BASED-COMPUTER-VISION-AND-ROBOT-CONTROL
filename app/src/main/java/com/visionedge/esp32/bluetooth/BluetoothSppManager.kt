package com.visionedge.esp32.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

data class PairedDevice(
    val name: String,
    val address: String
)

data class Esp32Telemetry(
    val distanceCm: Float? = null,
    val batteryV: Float? = null,
    val pwmLeft: Int? = null,
    val pwmRight: Int? = null,
    val lastAck: String? = null
)

fun parseEsp32TelemetryLine(line: String, previous: Esp32Telemetry): Esp32Telemetry {
    val trimmed = line.trim()
    if (!trimmed.startsWith("{")) {
        return previous.copy(lastAck = trimmed)
    }
    return try {
        val obj = org.json.JSONObject(trimmed)
        previous.copy(
            distanceCm = if (obj.has("dist")) obj.getDouble("dist").toFloat() else previous.distanceCm,
            batteryV = if (obj.has("bat")) obj.getDouble("bat").toFloat() else previous.batteryV,
            pwmLeft = if (obj.has("pwmL")) obj.getInt("pwmL") else previous.pwmLeft,
            pwmRight = if (obj.has("pwmR")) obj.getInt("pwmR") else previous.pwmRight
        )
    } catch (_: Exception) {
        previous.copy(lastAck = trimmed)
    }
}

sealed interface BtConnectionState {
    data object Disconnected : BtConnectionState
    data class Connecting(val deviceName: String) : BtConnectionState
    data class Connected(val deviceName: String, val address: String) : BtConnectionState
    data class Error(val message: String) : BtConnectionState
}

/**
 * Manages Bluetooth Classic SPP (Serial Port Profile) communication with ESP32.
 */
class BluetoothSppManager(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    private var socket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private var readerJob: Job? = null
    private var lastSendMs: Long = 0L

    @Volatile
    var minSendIntervalMs: Long = 200L

    private val _connectionState = MutableStateFlow<BtConnectionState>(BtConnectionState.Disconnected)
    val connectionState: StateFlow<BtConnectionState> = _connectionState.asStateFlow()

    private val _pairedDevices = MutableStateFlow<List<PairedDevice>>(emptyList())
    val pairedDevices: StateFlow<List<PairedDevice>> = _pairedDevices.asStateFlow()

    private val _serialLog = MutableStateFlow<List<String>>(emptyList())
    val serialLog: StateFlow<List<String>> = _serialLog.asStateFlow()

    private val _telemetry = MutableStateFlow(Esp32Telemetry())
    val telemetry: StateFlow<Esp32Telemetry> = _telemetry.asStateFlow()

    @SuppressLint("MissingPermission")
    fun refreshPairedDevices() {
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            _pairedDevices.value = emptyList()
            return
        }
        try {
            val bonded = btAdapter.bondedDevices.orEmpty()
            _pairedDevices.value = bonded
                .map { PairedDevice(name = it.name ?: "Unknown", address = it.address) }
                .sortedBy { it.name }
        } catch (e: SecurityException) {
            appendLog("PERM_ERR: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String) {
        val btAdapter = adapter ?: run {
            _connectionState.value = BtConnectionState.Error("Bluetooth unavailable")
            return
        }

        disconnect()

        scope.launch {
            try {
                val device: BluetoothDevice = btAdapter.getRemoteDevice(address)
                val name = device.name ?: address
                _connectionState.value = BtConnectionState.Connecting(name)
                btAdapter.cancelDiscovery()

                val btSocket: BluetoothSocket = try {
                    val sock = device.createRfcommSocketToServiceRecord(SPP_UUID)
                    sock.connect()
                    sock
                } catch (_: Exception) {
                    // Fallback for ESP32 Bluetooth Classic SPP on Android 10+ / 12+ / 14+ / 15+
                    val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    val sock = m.invoke(device, 1) as BluetoothSocket
                    sock.connect()
                    sock
                }

                socket = btSocket
                outputStream = btSocket.outputStream
                _connectionState.value = BtConnectionState.Connected(name, address)
                appendLog("LINK_UP: $name ($address)")

                startReader(btSocket)
            } catch (e: SecurityException) {
                disconnect()
                val msg = e.message ?: "Permission denied (BLUETOOTH_CONNECT required)"
                _connectionState.value = BtConnectionState.Error(msg)
                appendLog("PERM_ERR: $msg")
            } catch (e: Exception) {
                disconnect()
                val msg = e.message ?: "Connection failed"
                _connectionState.value = BtConnectionState.Error(msg)
                appendLog("ERR: $msg")
            }
        }
    }

    fun sendPacket(payload: String, force: Boolean = false): Boolean {
        val stream = outputStream ?: return false
        val now = System.currentTimeMillis()
        if (!force && (now - lastSendMs) < minSendIntervalMs) {
            return false
        }
        lastSendMs = now

        val line = if (payload.endsWith("\n")) payload else "$payload\n"
        scope.launch {
            try {
                synchronized(this@BluetoothSppManager) {
                    stream.write(line.toByteArray(Charsets.UTF_8))
                    stream.flush()
                }
                appendLog("TX: ${line.trim()}")
            } catch (e: Exception) {
                appendLog("TX_ERR: ${e.message}")
                disconnect()
            }
        }
        return true
    }

    private fun startReader(btSocket: BluetoothSocket) {
        readerJob?.cancel()
        readerJob = scope.launch {
            try {
                val reader = BufferedReader(InputStreamReader(btSocket.inputStream))
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isNotBlank()) {
                        val trimmed = line.trim()
                        _telemetry.value = parseEsp32TelemetryLine(trimmed, _telemetry.value)
                        appendLog("RX: $trimmed")
                    }
                }
            } catch (_: Exception) {
                // Socket closed
            }
        }
    }

    fun disconnect() {
        readerJob?.cancel()
        readerJob = null
        try {
            outputStream?.close()
        } catch (_: Exception) {
        }
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        outputStream = null
        socket = null
        if (_connectionState.value !is BtConnectionState.Disconnected) {
            _connectionState.value = BtConnectionState.Disconnected
            appendLog("LINK_DOWN")
        }
    }

    private fun appendLog(entry: String) {
        val current = _serialLog.value
        val next = (current + entry).takeLast(24)
        _serialLog.value = next
    }

    companion object {
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}
