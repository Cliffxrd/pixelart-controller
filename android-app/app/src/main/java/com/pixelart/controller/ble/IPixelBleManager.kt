package com.pixelart.controller.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import com.pixelart.controller.protocol.AckParser
import com.pixelart.controller.protocol.BleDeviceFilter
import com.pixelart.controller.protocol.DeviceInfo
import com.pixelart.controller.protocol.IPixelConstants
import com.pixelart.controller.protocol.IPixelProtocol
import com.pixelart.controller.protocol.NotifyEvent
import com.pixelart.controller.protocol.ProtocolWindow
import com.pixelart.controller.protocol.ScannedLedDevice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(val address: String, val name: String?) : ConnectionState
    data class Connected(val address: String, val info: DeviceInfo, val mtu: Int) : ConnectionState
    data class Error(val message: String) : ConnectionState
}

data class BleLogEntry(
    val timestamp: String,
    val direction: String, // "TX" | "RX" | "SYS"
    val message: String,
)

@SuppressLint("MissingPermission")
class IPixelBleManager(private val context: Context) {

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ioMutex = Mutex()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var negotiatedMtu: Int = 23
    private var currentDeviceName: String? = null
    private var scanCallback: ScanCallback? = null

    private var charWriteDeferred: CompletableDeferred<Int>? = null
    private var descWriteDeferred: CompletableDeferred<Int>? = null
    private var mtuDeferred: CompletableDeferred<Int>? = null
    private var servicesDeferred: CompletableDeferred<Int>? = null
    private var connectDeferred: CompletableDeferred<Int>? = null
    private val notifyChannel = Channel<NotifyEvent>(capacity = Channel.UNLIMITED)

    private val discoveredMap = LinkedHashMap<String, ScannedLedDevice>()

    private val _scannedDevices = MutableStateFlow<List<ScannedLedDevice>>(emptyList())
    val scannedDevices: StateFlow<List<ScannedLedDevice>> = _scannedDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _bleLog = MutableStateFlow<List<BleLogEntry>>(emptyList())
    val bleLog: StateFlow<List<BleLogEntry>> = _bleLog.asStateFlow()

    private fun log(direction: String, message: String) {
        val entry = BleLogEntry(timeFmt.format(Date()), direction, message)
        val updated = (_bleLog.value + entry).takeLast(120)
        _bleLog.value = updated
    }

    fun clearLog() {
        _bleLog.value = emptyList()
    }

    fun isBluetoothReady(): Boolean = adapter?.isEnabled == true

    fun startScan(showAll: Boolean = false, durationMs: Long = 10_000L) {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            log("SYS", "Bluetooth LE scanner unavailable (enable Bluetooth)")
            return
        }
        stopScan()
        discoveredMap.clear()
        _scannedDevices.value = emptyList()
        _isScanning.value = true
        log("SYS", "Starting BLE scan (showAll=$showAll)")

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val addr = device.address ?: return
                val name = result.scanRecord?.deviceName ?: device.name ?: "Unknown"
                val uuids = result.scanRecord?.serviceUuids?.map { it.uuid.toString().lowercase() }
                    ?: emptyList()
                val matched = BleDeviceFilter.isIpixelDevice(name, uuids)
                if (!showAll && !matched) return

                discoveredMap[addr] = ScannedLedDevice(
                    name = name,
                    address = addr,
                    rssi = result.rssi,
                    isIpixel = matched,
                    isTarget64x16 = BleDeviceFilter.isTarget64x16(name),
                    serviceUuids = uuids,
                )
                _scannedDevices.value = BleDeviceFilter.sortDevices(discoveredMap.values.toList())
            }

            override fun onScanFailed(errorCode: Int) {
                log("SYS", "BLE scan failed (code=$errorCode)")
                _isScanning.value = false
            }
        }
        scanCallback = callback

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanner.startScan(null, settings, callback)

        scope.launch {
            delay(durationMs)
            if (scanCallback === callback) {
                stopScan()
            }
        }
    }

    fun stopScan() {
        val cb = scanCallback ?: return
        scanCallback = null
        try {
            adapter?.bluetoothLeScanner?.stopScan(cb)
        } catch (_: Exception) {
        }
        _isScanning.value = false
        log("SYS", "BLE scan stopped (${_scannedDevices.value.size} device(s))")
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                log("SYS", "GATT connected to ${g.device.address}")
                connectDeferred?.complete(status)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                log("SYS", "GATT disconnected (status=$status)")
                connectDeferred?.completeExceptionally(IllegalStateException("Disconnected (status=$status)"))
                charWriteDeferred?.completeExceptionally(IllegalStateException("Disconnected"))
                descWriteDeferred?.completeExceptionally(IllegalStateException("Disconnected"))
                servicesDeferred?.completeExceptionally(IllegalStateException("Disconnected"))
                mtuDeferred?.completeExceptionally(IllegalStateException("Disconnected"))
                closeGattInternal()
                _connectionState.value = ConnectionState.Disconnected
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                negotiatedMtu = mtu
                log("SYS", "MTU negotiated: $mtu bytes")
            } else {
                log("SYS", "MTU change failed (status=$status), using $negotiatedMtu")
            }
            mtuDeferred?.complete(negotiatedMtu)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            servicesDeferred?.complete(status)
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            descWriteDeferred?.complete(status)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            charWriteDeferred?.complete(status)
        }

        // API 33+ callback
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            handleNotification(characteristic, value)
        }

        // API 31-32 fallback callback
        @Suppress("DEPRECATION")
        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            handleNotification(characteristic, characteristic.value ?: return)
        }
    }

    private fun handleNotification(characteristic: BluetoothGattCharacteristic, value: ByteArray) {
        if (characteristic.uuid != IPixelConstants.NOTIFY_CHAR_UUID) return
        val copy = value.copyOf()
        log("RX", IPixelProtocol.toHexString(copy))
        val event = AckParser.parse(copy, currentDeviceName)
        notifyChannel.trySend(event)
    }

    suspend fun connect(address: String, deviceName: String? = null): Result<DeviceInfo> = ioMutex.withLock {
        stopScan()
        closeGattInternal()

        val btAdapter = adapter ?: return@withLock Result.failure(IllegalStateException("Bluetooth unavailable"))
        val device = try {
            btAdapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            return@withLock Result.failure(e)
        }

        currentDeviceName = deviceName ?: device.name
        _connectionState.value = ConnectionState.Connecting(address, currentDeviceName)
        log("SYS", "Connecting to $address (${currentDeviceName ?: "?"})...")

        return@withLock try {
            connectDeferred = CompletableDeferred()
            val g = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                ?: error("connectGatt returned null")
            gatt = g

            withTimeout(12_000L) { connectDeferred!!.await() }

            // Discover GATT services first (safer on Android 12 BLE stacks)
            servicesDeferred = CompletableDeferred()
            check(g.discoverServices()) { "discoverServices() returned false" }
            val svcStatus = withTimeout(10_000L) { servicesDeferred!!.await() }
            check(svcStatus == BluetoothGatt.GATT_SUCCESS) { "Service discovery failed ($svcStatus)" }

            // Request MTU 512 immediately after service discovery
            mtuDeferred = CompletableDeferred()
            if (g.requestMtu(IPixelConstants.DEFAULT_MTU_REQUEST)) {
                negotiatedMtu = withTimeoutOrNull(4_000L) { mtuDeferred!!.await() } ?: 23
            }

            val service = g.getService(IPixelConstants.SERVICE_UUID)
                ?: g.services.firstOrNull {
                    it.getCharacteristic(IPixelConstants.WRITE_CHAR_UUID) != null &&
                        it.getCharacteristic(IPixelConstants.NOTIFY_CHAR_UUID) != null
                }
                ?: error("iPixel service 0x00FA / characteristics FA02+FA03 not found")

            writeChar = service.getCharacteristic(IPixelConstants.WRITE_CHAR_UUID)
                ?: error("Write characteristic 0xFA02 not found")
            notifyChar = service.getCharacteristic(IPixelConstants.NOTIFY_CHAR_UUID)
                ?: error("Notify characteristic 0xFA03 not found")

            // Mandatory CCCD (0x2902) enablement on 0xFA03 before sending commands
            check(g.setCharacteristicNotification(notifyChar, true)) {
                "setCharacteristicNotification(0xFA03) failed"
            }
            val cccd = notifyChar!!.getDescriptor(IPixelConstants.CCCD_UUID)
                ?: error("CCCD 0x2902 descriptor missing on 0xFA03")
            enableCccdAndAwait(g, cccd)
            log("SYS", "CCCD notifications enabled on 0xFA03")

            // Drain any stale notifications
            while (notifyChannel.tryReceive().isSuccess) {
            }

            // 1. Query 0x8001 Device Info + Sync Time
            writeChunksNoAck(IPixelProtocol.getDeviceInfoCommandNow())
            var info = awaitDeviceInfo(4_000L) ?: DeviceInfo.defaultFor64x16(currentDeviceName)

            // 2. Best-effort 0x8005 firmware version query (MCU 14.19 / BT 1.94)
            writeChunksNoAck(IPixelProtocol.getHwInfoCommand())
            val hw = awaitHwInfo(3_000L)
            if (hw != null) {
                info = info.copy(mcuVersion = hw.first, btVersion = hw.second)
            }

            log(
                "SYS",
                "Ready: ${info.width}x${info.height} | MCU ${info.mcuVersion} | BT ${info.btVersion} | MTU $negotiatedMtu",
            )
            _connectionState.value = ConnectionState.Connected(address, info, negotiatedMtu)
            Result.success(info)
        } catch (e: Exception) {
            log("SYS", "Connect failed: ${e.message}")
            closeGattInternal()
            _connectionState.value = ConnectionState.Error(e.message ?: "Connection failed")
            Result.failure(e)
        }
    }

    suspend fun disconnect() = ioMutex.withLock {
        closeGattInternal()
        _connectionState.value = ConnectionState.Disconnected
        log("SYS", "Disconnected by user")
    }

    private fun closeGattInternal() {
        val g = gatt
        gatt = null
        writeChar = null
        notifyChar = null
        negotiatedMtu = 23
        if (g != null) {
            try {
                g.disconnect()
            } catch (_: Exception) {
            }
            try {
                g.close()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun enableCccdAndAwait(g: BluetoothGatt, cccd: BluetoothGattDescriptor) {
        descWriteDeferred = CompletableDeferred()
        val value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                cccd.value = value
                g.writeDescriptor(cccd)
            }
        }
        check(started) { "writeDescriptor(CCCD) failed to start" }
        val status = withTimeout(5_000L) { descWriteDeferred!!.await() }
        check(status == BluetoothGatt.GATT_SUCCESS) { "CCCD write failed (status=$status)" }
    }

    private suspend fun writeChunksNoAck(data: ByteArray) {
        val g = gatt ?: error("Not connected")
        val ch = writeChar ?: error("Write characteristic unavailable")
        val chunks = IPixelProtocol.chunkForMtu(data, negotiatedMtu)
        for (chunk in chunks) {
            writeSingleChunk(g, ch, chunk)
        }
    }

    private suspend fun writeSingleChunk(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        chunk: ByteArray,
    ) {
        charWriteDeferred = CompletableDeferred()
        val preview = if (chunk.size > 24) {
            IPixelProtocol.toHexString(chunk.copyOfRange(0, 24)) + " ... (${chunk.size}B)"
        } else {
            IPixelProtocol.toHexString(chunk)
        }
        log("TX", preview)

        val started = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(
                ch,
                chunk,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            ) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                ch.value = chunk
                g.writeCharacteristic(ch)
            }
        }
        check(started) { "writeCharacteristic failed to start" }
        val status = withTimeout(5_000L) { charWriteDeferred!!.await() }
        check(status == BluetoothGatt.GATT_SUCCESS) { "writeCharacteristic failed (status=$status)" }
    }

    private suspend fun awaitDeviceInfo(timeoutMs: Long): DeviceInfo? = withTimeoutOrNull(timeoutMs) {
        while (true) {
            when (val ev = notifyChannel.receive()) {
                is NotifyEvent.DeviceInfoResponse -> return@withTimeoutOrNull ev.info
                else -> Unit
            }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    private suspend fun awaitHwInfo(timeoutMs: Long): Pair<String, String>? = withTimeoutOrNull(timeoutMs) {
        while (true) {
            when (val ev = notifyChannel.receive()) {
                is NotifyEvent.HwInfoResponse -> return@withTimeoutOrNull ev.mcuVersion to ev.btVersion
                else -> Unit
            }
        }
        @Suppress("UNREACHABLE_CODE")
        null
    }

    private suspend fun awaitAck(timeoutMs: Long) {
        val ack = withTimeoutOrNull(timeoutMs) {
            while (true) {
                when (val ev = notifyChannel.receive()) {
                    is NotifyEvent.WindowAck, is NotifyEvent.FinalAck -> return@withTimeoutOrNull ev
                    else -> Unit
                }
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }
        if (ack == null) {
            error("Timed out waiting for panel 0xFA03 ACK (${timeoutMs}ms)")
        }
    }

    suspend fun sendWindow(window: ProtocolWindow): Result<Unit> = sendWindows(listOf(window))

    suspend fun sendWindows(windows: List<ProtocolWindow>): Result<Unit> = ioMutex.withLock {
        val g = gatt ?: return@withLock Result.failure(IllegalStateException("Not connected"))
        val ch = writeChar ?: return@withLock Result.failure(IllegalStateException("Write characteristic unavailable"))
        return@withLock try {
            for (win in windows) {
                while (notifyChannel.tryReceive().isSuccess) {
                }
                val chunks = IPixelProtocol.chunkForMtu(win.data, negotiatedMtu)
                for (chunk in chunks) {
                    writeSingleChunk(g, ch, chunk)
                }
                if (win.requiresAck) {
                    awaitAck(IPixelConstants.DEFAULT_ACK_TIMEOUT_MS)
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            log("SYS", "TX error: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun sendCommand(bytes: ByteArray, requiresAck: Boolean = true): Result<Unit> =
        sendWindow(ProtocolWindow(bytes, requiresAck))

    fun release() {
        stopScan()
        closeGattInternal()
    }
}
