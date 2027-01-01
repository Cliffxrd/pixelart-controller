package com.pixelart.controller.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pixelart.controller.ble.ConnectionState
import com.pixelart.controller.render.ResizeMode
import kotlin.math.floor

private enum class AppTab(val label: String, val icon: ImageVector) {
    CONNECT("Connect", Icons.Default.Bluetooth),
    TEXT("Text", Icons.Default.TextFields),
    IMAGE("Image", Icons.Default.Image),
    PIXELS("Pixels", Icons.Default.Brush),
    MODES("Modes", Icons.Default.GraphicEq),
}

private val SWATCHES = listOf(
    "FFFFFF", "FF1744", "FF6D00", "FFD600", "76FF03", "00E676",
    "00F5D4", "00E5FF", "2979FF", "9B5DE5", "FF2E97", "000000",
)

class MainActivity : ComponentActivity() {
    private val viewModel: PixelArtViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PixelArtTheme {
                PixelArtApp(viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PixelArtApp(vm: PixelArtViewModel) {
    val context = LocalContext.current
    val connectionState by vm.connectionState.collectAsState()
    val statusMsg by vm.statusMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var currentTab by remember { mutableStateOf(AppTab.CONNECT) }

    LaunchedEffect(statusMsg) {
        statusMsg?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearStatus()
        }
    }

    val blePermissions = remember {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
        )
    }

    fun hasBlePermissions(): Boolean = blePermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    var permissionsGranted by remember { mutableStateOf(hasBlePermissions()) }
    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        permissionsGranted = result.values.all { it }
    }

    Scaffold(
        containerColor = BgDark,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = SurfaceDark,
                    titleContentColor = TextPrimary,
                ),
                title = {
                    Column {
                        Text("PixelArt Controller", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        val subtitle = when (val s = connectionState) {
                            is ConnectionState.Connected ->
                                "${s.info.deviceName ?: s.address} • ${s.info.width}×${s.info.height} • MCU ${s.info.mcuVersion}"
                            is ConnectionState.Connecting -> "Connecting to ${s.name ?: s.address}..."
                            is ConnectionState.Error -> "Error: ${s.message}"
                            ConnectionState.Disconnected -> "Offline Local BLE • No Internet / No GPS"
                        }
                        Text(subtitle, fontSize = 11.sp, color = NeonCyan)
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar(containerColor = SurfaceDark) {
                AppTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            when (currentTab) {
                AppTab.CONNECT -> ConnectSettingsTab(
                    vm = vm,
                    permissionsGranted = permissionsGranted,
                    onRequestPermissions = { permLauncher.launch(blePermissions) },
                )
                AppTab.TEXT -> TextTab(vm)
                AppTab.IMAGE -> ImageTab(vm)
                AppTab.PIXELS -> PixelArtTab(vm)
                AppTab.MODES -> ModesTab(vm)
            }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(14.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = TextPrimary)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun MatrixBitmapPreview(bitmap: Bitmap?, width: Int, height: Int, label: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF05070B))
            .border(1.dp, SurfaceVariantDark, RoundedCornerShape(10.dp))
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = label,
                filterQuality = FilterQuality.None,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("${width}×${height} Preview", color = TextMuted, fontSize = 12.sp)
            }
        }
        Text(label, color = TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchesRow(selectedHex: String, onSelect: (String) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SWATCHES.forEach { hex ->
            val col = Color(AndroidColor.parseColor("#$hex"))
            val selected = selectedHex.equals(hex, ignoreCase = true)
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(col)
                    .border(
                        width = if (selected) 3.dp else 1.dp,
                        color = if (selected) NeonCyan else Color(0xFF3A4158),
                        shape = CircleShape,
                    )
                    .clickable { onSelect(hex) }
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 1: Connect & Settings
// ---------------------------------------------------------------------------

@Composable
private fun ConnectSettingsTab(
    vm: PixelArtViewModel,
    permissionsGranted: Boolean,
    onRequestPermissions: () -> Unit,
) {
    val devices by vm.scannedDevices.collectAsState()
    val isScanning by vm.isScanning.collectAsState()
    val connState by vm.connectionState.collectAsState()
    val lastDevice by vm.lastDevice.collectAsState()
    val bleLog by vm.bleLog.collectAsState()

    var showAll by remember { mutableStateOf(false) }
    var manualMac by remember { mutableStateOf(lastDevice?.first.orEmpty()) }
    var brightness by remember { mutableIntStateOf(60) }
    var orientation by remember { mutableIntStateOf(0) }
    var powered by remember { mutableStateOf(true) }
    var slotNum by remember { mutableStateOf("1") }
    var showLog by remember { mutableStateOf(false) }

    val connected = connState as? ConnectionState.Connected

    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        if (!permissionsGranted) {
            SectionCard("Bluetooth Permissions Required (No Location)") {
                Text(
                    "Uses BLUETOOTH_SCAN (neverForLocation) and BLUETOOTH_CONNECT only. Zero GPS or Internet permissions.",
                    color = TextMuted,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = onRequestPermissions, modifier = Modifier.fillMaxWidth()) {
                    Text("Grant BLE Permissions")
                }
            }
        }

        SectionCard("BLE Discovery (0x00FA / LED_64*16)") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = {
                        if (!permissionsGranted) onRequestPermissions()
                        else if (isScanning) vm.stopScan()
                        else vm.startScan(showAll)
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (isScanning) "Stop Scan" else "Scan LED Panels")
                }
                if (connected != null) {
                    OutlinedButton(onClick = { vm.disconnect() }) {
                        Text("Disconnect", color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Show all BLE devices", fontSize = 13.sp, color = TextMuted)
                Switch(checked = showAll, onCheckedChange = { showAll = it })
            }

            lastDevice?.let { (addr, name) ->
                if (connected == null) {
                    OutlinedButton(
                        onClick = { if (permissionsGranted) vm.connect(addr, name) else onRequestPermissions() },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    ) {
                        Text("Reconnect ${name ?: addr}")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = manualMac,
                    onValueChange = { manualMac = it },
                    label = { Text("Manual MAC") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = { if (permissionsGranted) vm.connect(manualMac) else onRequestPermissions() },
                    enabled = manualMac.isNotBlank(),
                ) {
                    Text("Connect")
                }
            }

            if (devices.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                devices.forEach { dev ->
                    val isCurr = connected?.address == dev.address
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCurr) Color(0xFF102A24) else SurfaceVariantDark)
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(dev.name, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                                if (dev.isTarget64x16) {
                                    Text(
                                        "64×16",
                                        fontSize = 10.sp,
                                        color = BgDark,
                                        modifier = Modifier
                                            .background(NeonGreen, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    )
                                }
                            }
                            Text("${dev.address}  •  ${dev.rssi} dBm", fontSize = 11.sp, color = TextMuted)
                        }
                        Button(
                            onClick = { vm.connect(dev.address, dev.name) },
                            enabled = !isCurr,
                        ) {
                            Text(if (isCurr) "Connected" else "Connect", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (connected != null) {
            SectionCard("Connected Panel Info") {
                Text("Matrix: ${connected.info.width} × ${connected.info.height}", fontSize = 13.sp)
                Text("MCU Version: ${connected.info.mcuVersion}  |  BT Firmware: ${connected.info.btVersion}", fontSize = 13.sp)
                Text("Device Type: ${connected.info.deviceType} (LED Type ${connected.info.ledType})  |  MTU: ${connected.mtu}", fontSize = 12.sp, color = TextMuted)
            }
        }

        SectionCard("Panel Hardware Controls") {
            Text("Brightness: $brightness%${if (brightness == 0) " (Powers OFF)" else ""}", fontSize = 13.sp)
            Slider(
                value = brightness.toFloat(),
                onValueChange = {
                    brightness = it.toInt()
                    if (connected != null) vm.setBrightness(brightness)
                },
                valueRange = 0f..100f,
            )

            Text("Orientation", fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0, 1, 2, 3).forEach { o ->
                    FilterChip(
                        selected = orientation == o,
                        onClick = {
                            orientation = o
                            if (connected != null) vm.setOrientation(o)
                        },
                        label = { Text("${o * 90}°", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = {
                        powered = !powered
                        vm.setPower(powered)
                    },
                    enabled = connected != null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (powered) Color(0xFFD32F2F) else NeonGreen
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (powered) "Power OFF" else "Power ON", color = Color.White)
                }
                OutlinedButton(
                    onClick = { vm.syncTime() },
                    enabled = connected != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Sync Time")
                }
            }

            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = slotNum,
                    onValueChange = { slotNum = it.filter(Char::isDigit).take(3) },
                    label = { Text("Slot") },
                    singleLine = true,
                    modifier = Modifier.width(84.dp),
                )
                Button(
                    onClick = { vm.showSlot(slotNum.toIntOrNull() ?: 1) },
                    enabled = connected != null,
                    modifier = Modifier.weight(1f),
                ) { Text("Show") }
                OutlinedButton(
                    onClick = { vm.deleteSlot(slotNum.toIntOrNull() ?: 1) },
                    enabled = connected != null,
                    modifier = Modifier.weight(1f),
                ) { Text("Delete") }
            }

            TextButton(
                onClick = { vm.clearRom() },
                enabled = connected != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Clear Panel ROM", color = MaterialTheme.colorScheme.error)
            }
        }

        SectionCard("Live BLE Hex Debug Log (${bleLog.size})") {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { showLog = !showLog }) {
                    Text(if (showLog) "Hide Log" else "Expand Log")
                }
                TextButton(onClick = { vm.clearLog() }) { Text("Clear") }
            }
            if (showLog) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF05070B))
                        .padding(8.dp)
                ) {
                    bleLog.takeLast(40).forEach { entry ->
                        val col = when (entry.direction) {
                            "TX" -> NeonCyan
                            "RX" -> NeonGreen
                            else -> NeonAmber
                        }
                        Text(
                            "${entry.timestamp} [${entry.direction}] ${entry.message}",
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            color = col,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 2: Text (Offscreen Crisp PNG/GIF or Native 0x00 0x01)
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextTab(vm: PixelArtViewModel) {
    val preview by vm.textPreview.collectAsState()
    val connState by vm.connectionState.collectAsState()
    val info = vm.activeInfo

    var text by remember { mutableStateOf("HELLO LED!") }
    var fgHex by remember { mutableStateOf("00F5D4") }
    var bgHex by remember { mutableStateOf("000000") }
    var useOffscreen by remember { mutableStateOf(true) }
    var animation by remember { mutableIntStateOf(1) }
    var speed by remember { mutableIntStateOf(75) }
    var rainbowMode by remember { mutableIntStateOf(0) }
    var fontSize by remember { mutableIntStateOf(info.height.coerceAtMost(16)) }
    var saveSlot by remember { mutableIntStateOf(0) }

    LaunchedEffect(text, fgHex, bgHex, fontSize) {
        val fg = runCatching { AndroidColor.parseColor("#$fgHex") }.getOrDefault(AndroidColor.WHITE)
        val bg = runCatching { AndroidColor.parseColor("#$bgHex") }.getOrDefault(AndroidColor.BLACK)
        vm.refreshTextPreview(text, fg, bg, fontSize)
    }

    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        SectionCard("Offscreen Unifont + Twemoji Text") {
            MatrixBitmapPreview(preview, info.width, info.height, "Local ${info.width}×${info.height} Render Preview")
            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Message (text + bundled emojis)") },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = useOffscreen,
                    onClick = { useOffscreen = true },
                    label = { Text("Offscreen PNG/GIF", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = !useOffscreen,
                    onClick = { useOffscreen = false },
                    label = { Text("HW Text (0x0001)", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                )
            }

            Text("Text Color (#$fgHex)", fontSize = 12.sp, color = TextMuted, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            ColorSwatchesRow(fgHex) { fgHex = it }

            Text("Background (#$bgHex)", fontSize = 12.sp, color = TextMuted, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            ColorSwatchesRow(bgHex) { bgHex = it }

            Text("Animation", fontSize = 12.sp, color = TextMuted, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "Static", 1 to "Left", 2 to "Right", 3 to "Up", 4 to "Down").forEach { (id, label) ->
                    FilterChip(selected = animation == id, onClick = { animation = id }, label = { Text(label, fontSize = 11.sp) })
                }
            }

            Text("Speed: $speed%", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Slider(value = speed.toFloat(), onValueChange = { speed = it.toInt() }, valueRange = 0f..100f)

            Text("Font Size: ${fontSize}px", fontSize = 12.sp)
            Slider(value = fontSize.toFloat(), onValueChange = { fontSize = it.toInt() }, valueRange = 8f..32f)

            if (!useOffscreen) {
                Text("Rainbow Mode (HW): $rainbowMode", fontSize = 12.sp)
                Slider(value = rainbowMode.toFloat(), onValueChange = { rainbowMode = it.toInt() }, valueRange = 0f..9f, steps = 8)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Slot:", fontSize = 12.sp, color = TextMuted)
                listOf(0, 1, 2, 3, 4).forEach { s ->
                    FilterChip(
                        selected = saveSlot == s,
                        onClick = { saveSlot = s },
                        label = { Text(if (s == 0) "Live" else "$s", fontSize = 11.sp) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    vm.sendText(text, fgHex, bgHex, useOffscreen, animation, speed, rainbowMode, fontSize, saveSlot)
                },
                enabled = connState is ConnectionState.Connected,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Send Text to Panel")
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 3: Image / Animated GIF
// ---------------------------------------------------------------------------

@Composable
private fun ImageTab(vm: PixelArtViewModel) {
    val preview by vm.mediaPreview.collectAsState()
    val connState by vm.connectionState.collectAsState()
    val info = vm.activeInfo

    var resizeMode by remember { mutableStateOf(ResizeMode.CROP) }
    var crispScaling by remember { mutableStateOf(true) }
    var saveSlot by remember { mutableIntStateOf(0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.loadLocalMedia(uri, resizeMode, crispScaling)
        }
    }

    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        SectionCard("Local Image / Animated GIF Upload") {
            MatrixBitmapPreview(preview, info.width, info.height, "Prepared ${info.width}×${info.height} Frame")
            Spacer(Modifier.height(10.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = resizeMode == ResizeMode.CROP,
                    onClick = { resizeMode = ResizeMode.CROP },
                    label = { Text("Crop to Fill") },
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = resizeMode == ResizeMode.FIT,
                    onClick = { resizeMode = ResizeMode.FIT },
                    label = { Text("Fit (Letterbox)") },
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Crisp nearest-neighbor scaling", fontSize = 13.sp, color = TextMuted)
                Switch(checked = crispScaling, onCheckedChange = { crispScaling = it })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Slot:", fontSize = 12.sp, color = TextMuted)
                listOf(0, 1, 2, 3, 4).forEach { s ->
                    FilterChip(
                        selected = saveSlot == s,
                        onClick = { saveSlot = s },
                        label = { Text(if (s == 0) "Live" else "$s", fontSize = 11.sp) },
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { picker.launch(arrayOf("image/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Pick Local Image or GIF")
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { vm.sendLoadedMedia(saveSlot) },
                enabled = connState is ConnectionState.Connected && preview != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Upload to Panel")
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 4: Pixel Art Editor (64x16 touch-drag + tools + presets + local save)
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PixelArtTab(vm: PixelArtViewModel) {
    val grid by vm.pixelGrid.collectAsState()
    val presets by vm.presets.collectAsState()
    val savedDesigns by vm.savedDesigns.collectAsState()
    val connState by vm.connectionState.collectAsState()
    val info = vm.activeInfo

    var tool by remember { mutableStateOf(DrawTool.DRAW) }
    var colorHex by remember { mutableStateOf("00F5D4") }
    var designName by remember { mutableStateOf("") }
    var cellSizeDp by remember { mutableIntStateOf(16) }
    var saveSlot by remember { mutableIntStateOf(0) }

    val selectedColorInt = remember(colorHex) {
        runCatching { AndroidColor.parseColor("#$colorHex") }.getOrDefault(AndroidColor.CYAN)
    }

    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        SectionCard("Pixel Editor (${info.width}×${info.height})") {
            ColorSwatchesRow(colorHex) {
                colorHex = it
                if (tool == DrawTool.ERASE) tool = DrawTool.DRAW
            }
            Spacer(Modifier.height(8.dp))

            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DrawTool.entries.forEach { t ->
                    FilterChip(
                        selected = tool == t,
                        onClick = { tool = t },
                        label = { Text(t.name, fontSize = 11.sp) },
                    )
                }
                AssistChip(onClick = { vm.undo() }, label = { Text("Undo", fontSize = 11.sp) })
                AssistChip(onClick = { vm.clearGrid() }, label = { Text("Clear", fontSize = 11.sp) })
                AssistChip(
                    onClick = { cellSizeDp = if (cellSizeDp >= 22) 10 else cellSizeDp + 4 },
                    label = { Text("Zoom ${cellSizeDp}dp", fontSize = 11.sp) },
                )
            }

            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF05070B))
                    .border(1.dp, SurfaceVariantDark, RoundedCornerShape(8.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(6.dp)
            ) {
                val canvasW = (info.width * cellSizeDp).dp
                val canvasH = (info.height * cellSizeDp).dp
                Canvas(
                    modifier = Modifier
                        .size(canvasW, canvasH)
                        .pointerInput(info.width, info.height, tool, selectedColorInt) {
                            detectTapGestures { offset ->
                                val cellPx = size.width / info.width.toFloat()
                                val x = floor(offset.x / cellPx).toInt()
                                val y = floor(offset.y / cellPx).toInt()
                                vm.pushUndoSnapshot()
                                vm.applyPixelTool(x, y, tool, selectedColorInt) { picked ->
                                    colorHex = "%06X".format(picked and 0xFFFFFF)
                                    tool = DrawTool.DRAW
                                }
                            }
                        }
                        .pointerInput(info.width, info.height, tool, selectedColorInt) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    if (tool != DrawTool.FILL) vm.pushUndoSnapshot()
                                    val cellPx = size.width / info.width.toFloat()
                                    vm.applyPixelTool(
                                        floor(start.x / cellPx).toInt(),
                                        floor(start.y / cellPx).toInt(),
                                        tool,
                                        selectedColorInt,
                                    ) { picked ->
                                        colorHex = "%06X".format(picked and 0xFFFFFF)
                                    }
                                },
                                onDrag = { change, _ ->
                                    if (tool == DrawTool.DRAW || tool == DrawTool.ERASE) {
                                        change.consume()
                                        val cellPx = size.width / info.width.toFloat()
                                        vm.applyPixelTool(
                                            floor(change.position.x / cellPx).toInt(),
                                            floor(change.position.y / cellPx).toInt(),
                                            tool,
                                            selectedColorInt,
                                        ) {}
                                    }
                                },
                            )
                        }
                ) {
                    val cellW = size.width / info.width.toFloat()
                    val cellH = size.height / info.height.toFloat()
                    for (y in 0 until info.height) {
                        for (x in 0 until info.width) {
                            val pxColor = grid["$x,$y"]
                            drawRect(
                                color = if (pxColor != null) Color(pxColor) else Color(0xFF151A28),
                                topLeft = Offset(x * cellW + 0.5f, y * cellH + 0.5f),
                                size = Size(cellW - 1f, cellH - 1f),
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { vm.sendPixelGridAsPng(saveSlot) },
                    enabled = connState is ConnectionState.Connected,
                    modifier = Modifier.weight(1f),
                ) { Text("Send Fast PNG") }
                OutlinedButton(
                    onClick = { vm.sendPixelGridDiy() },
                    enabled = connState is ConnectionState.Connected,
                    modifier = Modifier.weight(1f),
                ) { Text("Send DIY") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Slot:", fontSize = 12.sp, color = TextMuted)
                listOf(0, 1, 2, 3, 4).forEach { s ->
                    FilterChip(
                        selected = saveSlot == s,
                        onClick = { saveSlot = s },
                        label = { Text(if (s == 0) "Live" else "$s", fontSize = 11.sp) },
                    )
                }
            }
        }

        SectionCard("Built-in 64×16 Offline Presets") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                presets.forEach { preset ->
                    AssistChip(
                        onClick = { vm.loadPreset(preset) },
                        label = { Text(preset.name, fontSize = 11.sp) },
                    )
                }
            }
        }

        SectionCard("Saved Local Designs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = designName,
                    onValueChange = { designName = it },
                    label = { Text("Design name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = {
                    vm.saveCurrentDesign(designName)
                    designName = ""
                }) { Text("Save") }
            }
            savedDesigns.forEach { d ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(d.name, modifier = Modifier.weight(1f), fontSize = 13.sp)
                    TextButton(onClick = { vm.loadSavedDesign(d) }) { Text("Load") }
                    TextButton(onClick = { vm.deleteSavedDesign(d.name) }) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 5: Clock & Rhythm Modes
// ---------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModesTab(vm: PixelArtViewModel) {
    val connState by vm.connectionState.collectAsState()
    val isConnected = connState is ConnectionState.Connected

    var clockStyle by remember { mutableIntStateOf(1) }
    var format24 by remember { mutableStateOf(true) }
    var showDate by remember { mutableStateOf(true) }

    var rhythmStyle by remember { mutableIntStateOf(0) }
    val levels = remember { mutableStateListOf(4, 8, 12, 10, 14, 9, 11, 7, 13, 6, 4) }

    var rhythm2Style by remember { mutableIntStateOf(0) }
    var rhythm2Time by remember { mutableIntStateOf(3) }

    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
        SectionCard("Clock Mode") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (0..8).forEach { s ->
                    FilterChip(selected = clockStyle == s, onClick = { clockStyle = s }, label = { Text("$s", fontSize = 11.sp) })
                }
            }
            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("24-Hour", fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = format24, onCheckedChange = { format24 = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show Date", fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = showDate, onCheckedChange = { showDate = it })
                }
            }
            Button(
                onClick = { vm.setClockMode(clockStyle, format24, showDate) },
                enabled = isConnected,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Activate Clock") }
        }

        SectionCard("Rhythm Mode v1 (11 Bands)") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (0..4).forEach { s ->
                    FilterChip(selected = rhythmStyle == s, onClick = { rhythmStyle = s }, label = { Text("Style $s", fontSize = 11.sp) })
                }
            }
            Spacer(Modifier.height(6.dp))
            levels.forEachIndexed { idx, value ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("B${idx + 1}", fontSize = 11.sp, modifier = Modifier.width(26.dp), color = TextMuted)
                    Slider(
                        value = value.toFloat(),
                        onValueChange = { levels[idx] = it.toInt() },
                        valueRange = 0f..15f,
                        modifier = Modifier.weight(1f).height(26.dp),
                    )
                    Text("$value", fontSize = 11.sp, modifier = Modifier.width(22.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            Button(
                onClick = { vm.setRhythm1(rhythmStyle, levels.toList()) },
                enabled = isConnected,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Apply Rhythm v1") }
        }

        SectionCard("Rhythm Mode v2") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 1).forEach { s ->
                    FilterChip(
                        selected = rhythm2Style == s,
                        onClick = { rhythm2Style = s },
                        label = { Text("Style $s") },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Text("Speed / Time: $rhythm2Time", fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            Slider(value = rhythm2Time.toFloat(), onValueChange = { rhythm2Time = it.toInt() }, valueRange = 0f..7f, steps = 6)
            Button(
                onClick = { vm.setRhythm2(rhythm2Style, rhythm2Time) },
                enabled = isConnected,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Apply Rhythm v2") }
        }
    }
}
