package com.pixelart.controller.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.pixelart.controller.ble.BleLogEntry
import com.pixelart.controller.ble.ConnectionState
import com.pixelart.controller.ble.IPixelBleManager
import com.pixelart.controller.data.DesignRepository
import com.pixelart.controller.data.PixelPreset
import com.pixelart.controller.data.SavedDesign
import com.pixelart.controller.protocol.DeviceInfo
import com.pixelart.controller.protocol.IPixelProtocol
import com.pixelart.controller.protocol.ScannedLedDevice
import com.pixelart.controller.render.OffscreenMatrixRenderer
import com.pixelart.controller.render.ResizeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class DrawTool { DRAW, ERASE, FILL, EYEDROPPER }

class PixelArtViewModel(application: Application) : AndroidViewModel(application) {

    val ble = IPixelBleManager(application.applicationContext)
    private val repo = DesignRepository(application.applicationContext)
    private val renderer = OffscreenMatrixRenderer(application.applicationContext)

    val scannedDevices: StateFlow<List<ScannedLedDevice>> = ble.scannedDevices
    val isScanning: StateFlow<Boolean> = ble.isScanning
    val connectionState: StateFlow<ConnectionState> = ble.connectionState
    val bleLog: StateFlow<List<BleLogEntry>> = ble.bleLog

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _lastDevice = MutableStateFlow(repo.getLastDevice())
    val lastDevice: StateFlow<Pair<String, String?>?> = _lastDevice.asStateFlow()

    private val _presets = MutableStateFlow(repo.loadPresets())
    val presets: StateFlow<List<PixelPreset>> = _presets.asStateFlow()

    private val _savedDesigns = MutableStateFlow(repo.loadSavedDesigns())
    val savedDesigns: StateFlow<List<SavedDesign>> = _savedDesigns.asStateFlow()

    private val _pixelGrid = MutableStateFlow<Map<String, Int>>(emptyMap())
    val pixelGrid: StateFlow<Map<String, Int>> = _pixelGrid.asStateFlow()

    private val _mediaPreview = MutableStateFlow<Bitmap?>(null)
    val mediaPreview: StateFlow<Bitmap?> = _mediaPreview.asStateFlow()

    private val _mediaPayload = MutableStateFlow<Pair<ByteArray, Boolean>?>(null)

    private val _textPreview = MutableStateFlow<Bitmap?>(null)
    val textPreview: StateFlow<Bitmap?> = _textPreview.asStateFlow()

    private val undoStack = ArrayDeque<Map<String, Int>>()
    private var brightnessJob: Job? = null
    private var poweredOffByBrightness = false

    val activeInfo: DeviceInfo
        get() = (connectionState.value as? ConnectionState.Connected)?.info
            ?: DeviceInfo.defaultFor64x16()

    fun clearStatus() {
        _statusMessage.value = null
    }

    private fun toast(msg: String) {
        _statusMessage.value = msg
    }

    fun startScan(showAll: Boolean) = ble.startScan(showAll = showAll)
    fun stopScan() = ble.stopScan()
    fun clearLog() = ble.clearLog()

    fun connect(address: String, name: String? = null) {
        viewModelScope.launch {
            val res = ble.connect(address.trim(), name)
            res.onSuccess { info ->
                repo.saveLastDevice(address.trim(), name)
                _lastDevice.value = address.trim() to name
                toast("Connected: ${info.width}×${info.height} (MCU ${info.mcuVersion})")
            }.onFailure { err ->
                toast("Connect failed: ${err.message}")
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            ble.disconnect()
            toast("Disconnected")
        }
    }

    fun setBrightness(level: Int) {
        brightnessJob?.cancel()
        brightnessJob = viewModelScope.launch {
            delay(110)
            if (level <= 0) {
                poweredOffByBrightness = true
                ble.sendCommand(IPixelProtocol.powerCommand(false))
                    .onFailure { toast("Brightness error: ${it.message}") }
            } else {
                if (poweredOffByBrightness) {
                    ble.sendCommand(IPixelProtocol.powerCommand(true))
                    poweredOffByBrightness = false
                }
                ble.sendCommand(IPixelProtocol.brightnessCommand(level))
                    .onFailure { toast("Brightness error: ${it.message}") }
            }
        }
    }

    fun setOrientation(orientation: Int) {
        viewModelScope.launch {
            ble.sendCommand(IPixelProtocol.orientationCommand(orientation))
                .onSuccess { toast("Rotated to ${orientation * 90}°") }
                .onFailure { toast("Rotate failed: ${it.message}") }
        }
    }

    fun setPower(on: Boolean) {
        viewModelScope.launch {
            poweredOffByBrightness = false
            ble.sendCommand(IPixelProtocol.powerCommand(on))
                .onSuccess { toast(if (on) "Power ON" else "Power OFF") }
                .onFailure { toast("Power failed: ${it.message}") }
        }
    }

    fun syncTime() {
        viewModelScope.launch {
            ble.sendCommand(IPixelProtocol.getDeviceInfoCommandNow(), requiresAck = false)
                .onSuccess { toast("Time synced") }
                .onFailure { toast("Time sync failed: ${it.message}") }
        }
    }

    fun clearRom() {
        viewModelScope.launch {
            ble.sendCommand(IPixelProtocol.clearRomCommand())
                .onSuccess { toast("ROM cleared") }
                .onFailure { toast("Clear ROM failed: ${it.message}") }
        }
    }

    fun showSlot(slot: Int) {
        viewModelScope.launch {
            ble.sendCommand(IPixelProtocol.showSlotCommand(slot))
                .onSuccess { toast("Showing slot $slot") }
                .onFailure { toast("Show slot failed: ${it.message}") }
        }
    }

    fun deleteSlot(slot: Int) {
        viewModelScope.launch {
            ble.sendCommand(IPixelProtocol.deleteSlotCommand(slot))
                .onSuccess { toast("Deleted slot $slot") }
                .onFailure { toast("Delete slot failed: ${it.message}") }
        }
    }

    fun refreshTextPreview(text: String, fgColor: Int, bgColor: Int, fontSize: Int) {
        viewModelScope.launch(Dispatchers.Default) {
            val info = activeInfo
            val prepared = renderer.renderTextToPng(text, info.width, info.height, fgColor, bgColor, fontSize)
            _textPreview.value = prepared.previewBitmap
        }
    }

    fun sendText(
        text: String,
        fgHex: String,
        bgHex: String,
        useOffscreen: Boolean,
        animation: Int,
        speed: Int,
        rainbowMode: Int,
        fontSize: Int,
        saveSlot: Int,
    ) {
        if (text.isBlank()) {
            toast("Enter text first")
            return
        }
        viewModelScope.launch {
            val info = activeInfo
            val fgColor = parseColorSafe(fgHex, Color.WHITE)
            val bgColor = parseColorSafe(bgHex, Color.BLACK)

            val res = withContext(Dispatchers.Default) {
                if (useOffscreen) {
                    val prepared = if (animation == 0) {
                        renderer.renderTextToPng(text, info.width, info.height, fgColor, bgColor, fontSize)
                    } else {
                        renderer.renderScrollingTextToGif(text, info.width, info.height, fgColor, bgColor, animation, speed, fontSize)
                    }
                    _textPreview.value = prepared.previewBitmap
                    val windows = if (prepared.isGif) {
                        IPixelProtocol.buildGifUploadWindows(prepared.bytes, saveSlot)
                    } else {
                        IPixelProtocol.buildPngUploadWindows(prepared.bytes, saveSlot)
                    }
                    Triple(windows, if (prepared.isGif) "GIF" else "PNG", prepared.bytes.size)
                } else {
                    val payload = renderer.encodeHardwareTextPayload(text, fgHex, bgHex, animation, speed, rainbowMode, fontSize)
                    Triple(IPixelProtocol.buildTextUploadWindows(payload, saveSlot), "HW", payload.size)
                }
            }

            ble.sendWindows(res.first)
                .onSuccess { toast("Text sent (${res.second}, ${res.third} B)") }
                .onFailure { toast("Text failed: ${it.message}") }
        }
    }

    fun loadLocalMedia(uri: Uri, mode: ResizeMode, crisp: Boolean) {
        viewModelScope.launch {
            try {
                val info = activeInfo
                val prepared = withContext(Dispatchers.IO) {
                    renderer.prepareLocalImageOrGif(
                        uri = uri,
                        resolver = getApplication<Application>().contentResolver,
                        targetWidth = info.width,
                        targetHeight = info.height,
                        resizeMode = mode,
                        crispScaling = crisp,
                    )
                }
                _mediaPreview.value = prepared.previewBitmap
                _mediaPayload.value = prepared.bytes to prepared.isGif
                val kind = if (prepared.isGif) "GIF" else "PNG"
                toast("Prepared $kind (${prepared.bytes.size} B)")
            } catch (e: Exception) {
                toast("Media error: ${e.message}")
            }
        }
    }

    fun sendLoadedMedia(saveSlot: Int) {
        val pair = _mediaPayload.value
        if (pair == null) {
            toast("Pick an image or GIF first")
            return
        }
        viewModelScope.launch {
            val windows = if (pair.second) {
                IPixelProtocol.buildGifUploadWindows(pair.first, saveSlot)
            } else {
                IPixelProtocol.buildPngUploadWindows(pair.first, saveSlot)
            }
            ble.sendWindows(windows)
                .onSuccess { toast("Uploaded ${if (pair.second) "GIF" else "PNG"} (${pair.first.size} B)") }
                .onFailure { toast("Upload failed: ${it.message}") }
        }
    }

    // Pixel art actions
    fun pushUndoSnapshot() {
        if (undoStack.size >= 20) undoStack.removeFirst()
        undoStack.addLast(_pixelGrid.value)
    }

    fun undo() {
        if (undoStack.isNotEmpty()) {
            _pixelGrid.value = undoStack.removeLast()
        }
    }

    fun clearGrid() {
        pushUndoSnapshot()
        _pixelGrid.value = emptyMap()
    }

    fun applyPixelTool(x: Int, y: Int, tool: DrawTool, color: Int, onPickColor: (Int) -> Unit) {
        val info = activeInfo
        if (x !in 0 until info.width || y !in 0 until info.height) return
        val key = "$x,$y"
        val current = _pixelGrid.value

        when (tool) {
            DrawTool.DRAW -> {
                if (current[key] != color) {
                    _pixelGrid.value = current + (key to color)
                }
            }
            DrawTool.ERASE -> {
                if (key in current) {
                    _pixelGrid.value = current - key
                }
            }
            DrawTool.EYEDROPPER -> {
                onPickColor(current[key] ?: Color.BLACK)
            }
            DrawTool.FILL -> {
                val target = current[key]
                if (target == color) return
                val next = current.toMutableMap()
                val stack = ArrayDeque<Pair<Int, Int>>()
                val visited = HashSet<String>()
                stack.addLast(x to y)
                while (stack.isNotEmpty()) {
                    val (cx, cy) = stack.removeLast()
                    val ck = "$cx,$cy"
                    if (cx !in 0 until info.width || cy !in 0 until info.height || !visited.add(ck)) continue
                    if (next[ck] != target) continue
                    next[ck] = color
                    stack.addLast(cx + 1 to cy)
                    stack.addLast(cx - 1 to cy)
                    stack.addLast(cx to cy + 1)
                    stack.addLast(cx to cy - 1)
                }
                _pixelGrid.value = next
            }
        }
    }

    fun loadPreset(preset: PixelPreset) {
        pushUndoSnapshot()
        _pixelGrid.value = preset.pixels
        toast("Loaded ${preset.name}")
    }

    fun saveCurrentDesign(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || _pixelGrid.value.isEmpty()) {
            toast("Enter a name and draw at least 1 pixel")
            return
        }
        val info = activeInfo
        _savedDesigns.value = repo.saveDesign(SavedDesign(trimmed, info.width, info.height, _pixelGrid.value))
        toast("Saved \"$trimmed\" locally")
    }

    fun loadSavedDesign(design: SavedDesign) {
        pushUndoSnapshot()
        _pixelGrid.value = design.pixels
        toast("Loaded \"${design.name}\"")
    }

    fun deleteSavedDesign(name: String) {
        _savedDesigns.value = repo.deleteDesign(name)
        toast("Deleted \"$name\"")
    }

    fun sendPixelGridAsPng(saveSlot: Int) {
        viewModelScope.launch {
            val info = activeInfo
            val png = withContext(Dispatchers.Default) {
                renderer.renderPixelGridToPng(_pixelGrid.value, info.width, info.height, Color.BLACK)
            }
            val windows = IPixelProtocol.buildPngUploadWindows(png, saveSlot)
            ble.sendWindows(windows)
                .onSuccess { toast("Sent ${info.width}×${info.height} PNG (${png.size} B)") }
                .onFailure { toast("PNG send failed: ${it.message}") }
        }
    }

    fun sendPixelGridDiy() {
        viewModelScope.launch {
            val grid = _pixelGrid.value
            val windows = buildList {
                add(com.pixelart.controller.protocol.ProtocolWindow(IPixelProtocol.funModeCommand(true), requiresAck = true))
                for ((key, col) in grid) {
                    val parts = key.split(",")
                    if (parts.size != 2) continue
                    val x = parts[0].toIntOrNull() ?: continue
                    val y = parts[1].toIntOrNull() ?: continue
                    add(
                        IPixelProtocol.setPixelCommand(
                            x,
                            y,
                            Color.red(col),
                            Color.green(col),
                            Color.blue(col),
                        )
                    )
                }
            }
            ble.sendWindows(windows)
                .onSuccess { toast("Streamed ${grid.size} DIY pixel(s)") }
                .onFailure { toast("DIY send failed: ${it.message}") }
        }
    }

    fun setClockMode(style: Int, format24: Boolean, showDate: Boolean) {
        viewModelScope.launch {
            ble.sendCommand(IPixelProtocol.clockModeCommand(style, format24, showDate))
                .onSuccess { toast("Clock style $style active") }
                .onFailure { toast("Clock failed: ${it.message}") }
        }
    }

    fun setRhythm1(style: Int, levels: List<Int>) {
        viewModelScope.launch {
            ble.sendWindow(IPixelProtocol.rhythmModeCommand(style, levels))
                .onSuccess { toast("Rhythm v1 applied") }
                .onFailure { toast("Rhythm v1 failed: ${it.message}") }
        }
    }

    fun setRhythm2(style: Int, time: Int) {
        viewModelScope.launch {
            ble.sendWindow(IPixelProtocol.rhythmMode2Command(style, time))
                .onSuccess { toast("Rhythm v2 applied") }
                .onFailure { toast("Rhythm v2 failed: ${it.message}") }
        }
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int = try {
        Color.parseColor("#" + hex.trim().removePrefix("#"))
    } catch (_: Exception) {
        fallback
    }

    override fun onCleared() {
        super.onCleared()
        ble.release()
    }
}
