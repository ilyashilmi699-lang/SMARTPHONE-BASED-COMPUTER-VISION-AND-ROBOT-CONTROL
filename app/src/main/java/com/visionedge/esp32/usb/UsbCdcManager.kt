package com.visionedge.esp32.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import com.visionedge.esp32.bluetooth.BtConnectionState
import com.visionedge.esp32.bluetooth.Esp32Telemetry
import com.visionedge.esp32.bluetooth.parseEsp32TelemetryLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class UsbDeviceItem(
    val deviceId: Int,
    val name: String,
    val vendorId: Int,
    val productId: Int
)

/**
 * Wired USB CDC-ACM host manager for ESP32-S3 Native USB CDC (GPIO 19/20).
 */
class UsbCdcManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val usbManager = context.getSystemService(Context.USB_SERVICE) as? UsbManager

    private var connection: UsbDeviceConnection? = null
    private var commInterface: UsbInterface? = null
    private var dataInterface: UsbInterface? = null
    private var inEndpoint: UsbEndpoint? = null
    private var outEndpoint: UsbEndpoint? = null
    private var readerJob: Job? = null
    private var pendingDevice: UsbDevice? = null
    private var lastSendMs: Long = 0L

    @Volatile
    var minSendIntervalMs: Long = 200L

    private val _connectionState = MutableStateFlow<BtConnectionState>(BtConnectionState.Disconnected)
    val connectionState: StateFlow<BtConnectionState> = _connectionState.asStateFlow()

    private val _usbDevices = MutableStateFlow<List<UsbDeviceItem>>(emptyList())
    val usbDevices: StateFlow<List<UsbDeviceItem>> = _usbDevices.asStateFlow()

    private val _serialLog = MutableStateFlow<List<String>>(emptyList())
    val serialLog: StateFlow<List<String>> = _serialLog.asStateFlow()

    private val _telemetry = MutableStateFlow(Esp32Telemetry())
    val telemetry: StateFlow<Esp32Telemetry> = _telemetry.asStateFlow()

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val device = pendingDevice
            pendingDevice = null
            if (granted && device != null) {
                openDevice(device)
            } else {
                _connectionState.value = BtConnectionState.Error("USB permission denied")
                appendLog("USB_PERM_DENIED")
            }
        }
    }

    init {
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(permissionReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(permissionReceiver, filter)
        }
    }

    fun refreshDevices() {
        val mgr = usbManager ?: return
        _usbDevices.value = mgr.deviceList.values
            .map { dev ->
                val label = dev.productName?.takeIf { it.isNotBlank() }
                    ?: dev.deviceName
                    ?: "USB Device"
                UsbDeviceItem(
                    deviceId = dev.deviceId,
                    name = label,
                    vendorId = dev.vendorId,
                    productId = dev.productId
                )
            }
            .sortedBy { it.name }
    }

    fun connect(deviceId: Int) {
        val mgr = usbManager ?: run {
            _connectionState.value = BtConnectionState.Error("USB Host unavailable")
            return
        }
        val device = mgr.deviceList.values.find { it.deviceId == deviceId } ?: run {
            _connectionState.value = BtConnectionState.Error("USB device not found")
            return
        }

        disconnect()

        if (mgr.hasPermission(device)) {
            openDevice(device)
        } else {
            try {
                pendingDevice = device
                val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                } else {
                    PendingIntent.FLAG_UPDATE_CURRENT
                }
                val permIntent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
                val intent = PendingIntent.getBroadcast(context, 0, permIntent, flags)
                _connectionState.value = BtConnectionState.Connecting(device.productName ?: "USB")
                mgr.requestPermission(device, intent)
            } catch (e: Exception) {
                pendingDevice = null
                _connectionState.value = BtConnectionState.Error(e.message ?: "USB permission error")
                appendLog("USB_ERR: ${e.message}")
            }
        }
    }

    private fun openDevice(device: UsbDevice) {
        val mgr = usbManager ?: return
        scope.launch {
            try {
                var foundComm: UsbInterface? = null
                var foundData: UsbInterface? = null
                var epIn: UsbEndpoint? = null
                var epOut: UsbEndpoint? = null

                for (i in 0 until device.interfaceCount) {
                    val intf = device.getInterface(i)
                    if (intf.interfaceClass == UsbConstants.USB_CLASS_COMM && foundComm == null) {
                        foundComm = intf
                    }
                    if (intf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA || foundData == null) {
                        var candidateIn: UsbEndpoint? = null
                        var candidateOut: UsbEndpoint? = null
                        for (e in 0 until intf.endpointCount) {
                            val ep = intf.getEndpoint(e)
                            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                                if (ep.direction == UsbConstants.USB_DIR_IN) candidateIn = ep
                                else if (ep.direction == UsbConstants.USB_DIR_OUT) candidateOut = ep
                            }
                        }
                        if (candidateIn != null && candidateOut != null) {
                            foundData = intf
                            epIn = candidateIn
                            epOut = candidateOut
                            if (intf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) break
                        }
                    }
                }

                if (foundData == null || epIn == null || epOut == null) {
                    _connectionState.value = BtConnectionState.Error("No USB CDC endpoints")
                    return@launch
                }

                val conn = mgr.openDevice(device) ?: run {
                    _connectionState.value = BtConnectionState.Error("Cannot open USB device")
                    return@launch
                }

                foundComm?.let { conn.claimInterface(it, true) }
                if (!conn.claimInterface(foundData, true)) {
                    conn.close()
                    _connectionState.value = BtConnectionState.Error("Cannot claim USB interface")
                    return@launch
                }

                // Configure CDC-ACM 115200 8N1 & assert DTR + RTS
                val commIdx = foundComm?.id ?: foundData.id
                val lineCoding = byteArrayOf(
                    0x00, 0xC2.toByte(), 0x01, 0x00, // 115200 little-endian
                    0x00, // 1 stop bit
                    0x00, // no parity
                    0x08  // 8 data bits
                )
                conn.controlTransfer(0x21, 0x20, 0, commIdx, lineCoding, lineCoding.size, 500)
                conn.controlTransfer(0x21, 0x22, 0x03, commIdx, null, 0, 500)

                connection = conn
                commInterface = foundComm
                dataInterface = foundData
                inEndpoint = epIn
                outEndpoint = epOut

                val name = device.productName?.takeIf { it.isNotBlank() } ?: "ESP32-S3 USB"
                _connectionState.value = BtConnectionState.Connected(name, device.deviceId.toString())
                appendLog("USB_LINK: $name")
                startReader(conn, epIn)
            } catch (e: Exception) {
                disconnect()
                _connectionState.value = BtConnectionState.Error(e.message ?: "USB connect failed")
            }
        }
    }

    fun sendPacket(payload: String, force: Boolean = false): Boolean {
        val conn = connection ?: return false
        val epOut = outEndpoint ?: return false
        if (_connectionState.value !is BtConnectionState.Connected) return false

        val now = System.currentTimeMillis()
        if (!force && (now - lastSendMs) < minSendIntervalMs) return false
        lastSendMs = now

        val line = if (payload.endsWith("\n")) payload else "$payload\n"
        val bytes = line.toByteArray(Charsets.UTF_8)

        scope.launch {
            try {
                val written = synchronized(this@UsbCdcManager) {
                    conn.bulkTransfer(epOut, bytes, bytes.size, 500)
                }
                if (written >= 0) {
                    appendLog("TX: ${line.trim()}")
                } else {
                    appendLog("USB_TX_ERR: $written")
                }
            } catch (e: Exception) {
                appendLog("USB_TX_ERR: ${e.message}")
                disconnect()
            }
        }
        return true
    }

    private fun startReader(conn: UsbDeviceConnection, epIn: UsbEndpoint) {
        readerJob?.cancel()
        readerJob = scope.launch {
            val buf = ByteArray(512)
            val sb = StringBuilder()
            while (connection === conn) {
                val n = conn.bulkTransfer(epIn, buf, buf.size, 250)
                if (n > 0) {
                    val chunk = String(buf, 0, n, Charsets.UTF_8)
                    for (ch in chunk) {
                        if (ch == '\n') {
                            val line = sb.toString().trim()
                            sb.setLength(0)
                            if (line.isNotBlank()) {
                                _telemetry.value = parseEsp32TelemetryLine(line, _telemetry.value)
                                appendLog("RX: $line")
                            }
                        } else if (sb.length < 512) {
                            sb.append(ch)
                        }
                    }
                }
            }
        }
    }

    fun disconnect() {
        readerJob?.cancel()
        readerJob = null
        try {
            dataInterface?.let { connection?.releaseInterface(it) }
            commInterface?.let { connection?.releaseInterface(it) }
            connection?.close()
        } catch (_: Exception) {
        }
        connection = null
        dataInterface = null
        commInterface = null
        inEndpoint = null
        outEndpoint = null
        if (_connectionState.value !is BtConnectionState.Disconnected) {
            _connectionState.value = BtConnectionState.Disconnected
            appendLog("USB_DOWN")
        }
    }

    fun close() {
        disconnect()
        try {
            context.unregisterReceiver(permissionReceiver)
        } catch (_: Exception) {
        }
    }

    private fun appendLog(entry: String) {
        _serialLog.value = (_serialLog.value + entry).takeLast(24)
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "com.visionedge.esp32.USB_PERMISSION"
    }
}
