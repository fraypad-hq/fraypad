package com.fraypad.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
fun App(platform: PlatformServices = remember { createPlatformServices() }) {
    val client = remember { FraypadClient(platform) }
    val store = remember { LayoutStore(platform) }
    val units = remember {
        LayoutDefaults.createDefaultUnits().also { store.loadActive(it) }
    }

    val savedServer = remember { platform.loadSetting("server_addr") }
    var serverAddr by remember {
        mutableStateOf(savedServer ?: "192.168.1.10:54321")
    }
    var digitalTriggers by remember {
        mutableStateOf(platform.loadSetting("digital_triggers") == "true")
    }
    var floatingLeftStick by remember {
        mutableStateOf(platform.loadSetting("floating_left_stick") != "false")
    }
    var gyroSteering by remember {
        mutableStateOf(platform.loadSetting("gyro_steering") == "true")
    }
    var gyroSensitivity by remember {
        mutableFloatStateOf(platform.loadSetting("gyro_sensitivity")?.toFloatOrNull()?.coerceIn(0.5f, 3.5f) ?: 1.5f)
    }
    var invertScroll by remember {
        mutableStateOf(platform.loadSetting("invert_scroll") == "true")
    }
    var isKbm by remember { mutableStateOf(false) }
    var layoutEditing by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(savedServer == null) }
    var showSlots by remember { mutableStateOf(false) }
    var resetToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(client.openSettingsRequested) {
        if (client.openSettingsRequested) {
            showSettings = true
            client.consumeOpenSettings()
        }
    }

    LaunchedEffect(showSettings) {
        if (showSettings && !client.hasScannedLan && !client.discoveryScanning) {
            client.scanLan()
        }
    }

    LaunchedEffect(gyroSteering, gyroSensitivity, isKbm, layoutEditing) {
        platform.setGyroSensitivity(gyroSensitivity)
        if (gyroSteering && !isKbm && !layoutEditing) {
            platform.setGyroListener { steerX -> client.sendStickLeftX(steerX) }
        } else {
            platform.setGyroListener(null)
        }
    }

    DisposableEffect(Unit) {
        platform.setLifecycleCallbacks(
            onPause = {
                client.neutralizeAll()
                platform.setLowLatencyWifi(false)
                platform.setGyroListener(null)
                resetToken++
            },
            onResume = {
                if (client.connState == ConnState.Connected || client.connState == ConnState.Connecting) {
                    platform.setLowLatencyWifi(true)
                }
                if (gyroSteering && !isKbm && !layoutEditing) {
                    platform.setGyroListener { steerX -> client.sendStickLeftX(steerX) }
                }
            },
        )
        if (savedServer != null) {
            client.setServer(serverAddr)
            client.connect()
        }
        onDispose {
            platform.setLifecycleCallbacks(null, null)
            platform.setGyroListener(null)
            client.disconnect(sendBye = true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D12))
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                if (isKbm && !layoutEditing) {
                    KbmView(client = client, platform = platform, invertScroll = invertScroll)
                } else {
                    GamepadCanvas(
                        client = client,
                        platform = platform,
                        units = units,
                        digitalTriggers = digitalTriggers,
                        floatingLeftStick = floatingLeftStick,
                        layoutEditing = layoutEditing,
                        resetToken = resetToken,
                        onLayoutChanged = { store.saveActive(units) },
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xE611141C))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val statusCol = if (client.statusIsError) Color(0xFFFF6666) else Color(0xFF66FF80)
                BasicText(
                    text = if (layoutEditing) "Drag units to move • Drag corner to resize" else client.statusText,
                    style = TextStyle(color = if (layoutEditing) Color(0xFF8AB4F8) else statusCol, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    modifier = Modifier.weight(1f),
                )

                if (layoutEditing) {
                    BarButton("Reset") { store.resetActive(units) }
                    BarButton("Layouts") { showSlots = true }
                    BarButton("Done", accent = Color(0xFF2E6B47)) {
                        store.saveActive(units)
                        layoutEditing = false
                    }
                } else {
                    if (gyroSteering && !isKbm) {
                        BarButton("Zero Gyro") { platform.calibrateGyro() }
                    }
                    if (!isKbm) {
                        BarButton("Layout") {
                            client.neutralizeAll()
                            resetToken++
                            layoutEditing = true
                        }
                    }
                    BarButton(if (isKbm) "Pad" else "KBM") {
                        client.neutralizeAll()
                        resetToken++
                        isKbm = !isKbm
                    }
                    BarButton("Settings") { showSettings = true }
                }
            }
        }

        if (showSettings) {
            SettingsOverlay(
                initialServer = serverAddr,
                scanning = client.discoveryScanning,
                hasScanned = client.hasScannedLan,
                discoveredServers = client.discoveredServers,
                onScanLan = { client.scanLan() },
                digitalTriggers = digitalTriggers,
                floatingLeftStick = floatingLeftStick,
                gyroSteering = gyroSteering,
                gyroSensitivity = gyroSensitivity,
                invertScroll = invertScroll,
                onToggleDigital = { enabled ->
                    digitalTriggers = enabled
                    platform.saveSetting("digital_triggers", enabled.toString())
                },
                onToggleFloatingStick = { enabled ->
                    floatingLeftStick = enabled
                    platform.saveSetting("floating_left_stick", enabled.toString())
                },
                onToggleGyro = { enabled ->
                    gyroSteering = enabled
                    platform.saveSetting("gyro_steering", enabled.toString())
                    if (!enabled) client.sendStickLeftX(0f)
                },
                onGyroSensitivityChanged = { sens ->
                    gyroSensitivity = sens
                    platform.setGyroSensitivity(sens)
                    platform.saveSetting("gyro_sensitivity", sens.toString())
                },
                onToggleInvertScroll = { enabled ->
                    invertScroll = enabled
                    platform.saveSetting("invert_scroll", enabled.toString())
                },
                onServerChanged = { entered ->
                    val clean = entered.trim()
                    if (clean.isNotEmpty()) {
                        serverAddr = clean
                        platform.saveSetting("server_addr", clean)
                    }
                },
                onSaveAndConnect = { entered ->
                    val clean = entered.trim()
                    if (clean.isNotEmpty()) {
                        serverAddr = clean
                        platform.saveSetting("server_addr", clean)
                        client.setServer(clean)
                        client.connect()
                        showSettings = false
                    }
                },
                onReconnect = { entered ->
                    val clean = entered.trim()
                    if (clean.isNotEmpty()) {
                        serverAddr = clean
                        platform.saveSetting("server_addr", clean)
                    }
                    client.setServer(serverAddr)
                    client.connect()
                    showSettings = false
                },
                onDisconnect = { client.disconnect(sendBye = true) },
                onClose = { showSettings = false },
            )
        }

        if (showSlots) {
            LayoutSlotsOverlay(
                store = store,
                units = units,
                platform = platform,
                onClose = { showSlots = false },
            )
        }
    }
}

@Composable
private fun BarButton(
    text: String,
    accent: Color = Color(0xFF1D222E),
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(accent)
            .border(1.dp, Color(0xFF333C4D), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF10131B))
            .clickable { onToggle(!checked) }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            label,
            style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 13.sp),
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .width(42.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (checked) Color(0xFF2EA043) else Color(0xFF30363D))
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier = Modifier
                    .width(18.dp)
                    .height(18.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Color.White),
            )
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    minVal: Float,
    maxVal: Float,
    onValueChanged: (Float) -> Unit,
) {
    val fraction = ((value - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
    val display = "${((value * 10f).roundToInt() / 10f)}x"
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF10131B))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText(label, style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 13.sp), modifier = Modifier.weight(1f))
            BasicText(display, style = TextStyle(color = Color(0xFF47C766), fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp)
                .pointerInput(minVal, maxVal) {
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val ch = ev.changes.firstOrNull() ?: continue
                            ch.consume()
                            if (ch.pressed && size.width > 0) {
                                val f = (ch.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                val next = minVal + f * (maxVal - minVal)
                                onValueChanged(((next * 10f).roundToInt() / 10f).coerceIn(minVal, maxVal))
                            }
                        }
                    }
                },
        ) {
            val cy = size.height * 0.5f
            val trackH = 5f
            drawRoundRect(
                Color(0xFF30363D),
                Offset(0f, cy - trackH * 0.5f),
                Size(size.width, trackH),
                CornerRadius(trackH * 0.5f, trackH * 0.5f),
            )
            val fillW = size.width * fraction
            drawRoundRect(
                Color(0xFF2EA043),
                Offset(0f, cy - trackH * 0.5f),
                Size(fillW, trackH),
                CornerRadius(trackH * 0.5f, trackH * 0.5f),
            )
            drawCircle(Color.White, radius = 9f, center = Offset(fillW.coerceIn(9f, size.width - 9f), cy))
        }
    }
}

@Composable
private fun SettingsOverlay(
    initialServer: String,
    scanning: Boolean,
    hasScanned: Boolean,
    discoveredServers: List<DiscoveredServer>,
    onScanLan: () -> Unit,
    digitalTriggers: Boolean,
    floatingLeftStick: Boolean,
    gyroSteering: Boolean,
    gyroSensitivity: Float,
    invertScroll: Boolean,
    onToggleDigital: (Boolean) -> Unit,
    onToggleFloatingStick: (Boolean) -> Unit,
    onToggleGyro: (Boolean) -> Unit,
    onGyroSensitivityChanged: (Float) -> Unit,
    onToggleInvertScroll: (Boolean) -> Unit,
    onServerChanged: (String) -> Unit,
    onSaveAndConnect: (String) -> Unit,
    onReconnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onClose: () -> Unit,
) {
    var text by remember(initialServer) { mutableStateOf(initialServer) }
    var showServerPicker by remember { mutableStateOf(false) }
    var manualEntry by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(onClick = onClose)
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF151922))
                .border(1.5.dp, Color(0xFF333D52), RoundedCornerShape(14.dp))
                .clickable(enabled = false, onClick = {})
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    "Fraypad Server",
                    style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f),
                )
                BarButton("X", onClick = onClose)
            }

            BasicText(
                "Run fraypad on your PC, then scan LAN or enter its IP:port.",
                style = TextStyle(color = Color(0xFF8C98AD), fontSize = 12.sp),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BarButton(if (scanning) "Scanning..." else "Scan LAN", onClick = onScanLan)
                when {
                    scanning -> {
                        BasicText(
                            "Looking for servers on LAN...",
                            style = TextStyle(color = Color(0xFF9FB0CC), fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    hasScanned && discoveredServers.isEmpty() -> {
                        BasicText(
                            "No servers found on LAN",
                            style = TextStyle(color = Color(0xFFE09F3E), fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    discoveredServers.size == 1 -> {
                        val srv = discoveredServers.first()
                        val label = srv.name.ifBlank { srv.host }
                        BasicText(
                            "Found server: $label (${srv.address})",
                            style = TextStyle(color = Color(0xFF63D488), fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                        BarButton("Connect", accent = Color(0xFF245C3B)) {
                            text = srv.address
                            onSaveAndConnect(srv.address)
                        }
                    }
                    discoveredServers.size >= 2 -> {
                        BarButton(
                            "Multiple servers found, please pick one",
                            accent = Color(0xFF28466B),
                        ) {
                            showServerPicker = true
                        }
                    }
                }
            }

            ToggleRow("Manual IP Entry", manualEntry) { manualEntry = it }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (manualEntry) Color(0xFF0E1118) else Color(0xFF0A0C11))
                    .border(
                        1.dp,
                        if (manualEntry) Color(0xFF384256) else Color(0xFF232936),
                        RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        onServerChanged(it)
                    },
                    enabled = manualEntry,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = if (manualEntry) Color(0xFFE6ECF5) else Color(0xFF5D6675),
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(Color(0xFF47C766)),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            ToggleRow("Floating Left Stick (snap to touch)", floatingLeftStick, onToggleFloatingStick)
            ToggleRow("Digital LT / RT (hold = 100%)", digitalTriggers, onToggleDigital)
            ToggleRow("Invert Trackpad Scroll", invertScroll, onToggleInvertScroll)
            ToggleRow("Gyro Tilt Steering (L-Stick X)", gyroSteering, onToggleGyro)
            if (gyroSteering) {
                SliderRow("Gyro Sensitivity", gyroSensitivity, 0.5f, 3.5f, onGyroSensitivityChanged)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BarButton("Save & Connect", accent = Color(0xFF245C3B)) { onSaveAndConnect(text) }
                BarButton("Reconnect") { onReconnect(text) }
                BarButton("Disconnect", accent = Color(0xFF522328), onClick = onDisconnect)
            }
        }

        if (showServerPicker) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xAA000000))
                    .clickable { showServerPicker = false },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .width(380.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1A202C))
                        .border(1.5.dp, Color(0xFF3E4B63), RoundedCornerShape(12.dp))
                        .clickable(enabled = false, onClick = {})
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicText(
                            "Select Fraypad Server",
                            style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 15.sp, fontWeight = FontWeight.Bold),
                            modifier = Modifier.weight(1f),
                        )
                        BarButton("X") { showServerPicker = false }
                    }
                    for (srv in discoveredServers) {
                        val title = srv.name.ifBlank { srv.host }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF10141C))
                                .border(1.dp, Color(0xFF2F394D), RoundedCornerShape(8.dp))
                                .clickable {
                                    text = srv.address
                                    showServerPicker = false
                                    onSaveAndConnect(srv.address)
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                BasicText(
                                    title,
                                    style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                                )
                                BasicText(
                                    "${srv.address} • ${srv.activeSlots}/4 players",
                                    style = TextStyle(color = Color(0xFF8C98AD), fontSize = 11.sp),
                                )
                            }
                            BasicText(
                                "Connect",
                                style = TextStyle(color = Color(0xFF63D488), fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutSlotsOverlay(
    store: LayoutStore,
    units: List<LayoutUnitState>,
    platform: PlatformServices,
    onClose: () -> Unit,
) {
    var slotName by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(480.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF151922))
                .border(1.5.dp, Color(0xFF333D52), RoundedCornerShape(14.dp))
                .clickable(enabled = false, onClick = {})
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    "Layout Slots",
                    style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f),
                )
                BarButton("X", onClick = onClose)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0E1118))
                        .border(1.dp, Color(0xFF384256), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    if (slotName.isEmpty()) {
                        BasicText("Slot name...", style = TextStyle(color = Color(0xFF5D687A), fontSize = 13.sp))
                    }
                    BasicTextField(
                        value = slotName,
                        onValueChange = { slotName = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color(0xFFE6ECF5), fontSize = 13.sp),
                        cursorBrush = SolidColor(Color(0xFF47C766)),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BarButton("Save As", accent = Color(0xFF245C3B)) {
                    store.saveSlot(slotName, units)
                    feedback = "Saved '$slotName'."
                    slotName = ""
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0E1118))
                    .padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(store.slots.keys.toList()) { name ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF181D29))
                            .clickable {
                                store.loadSlot(name, units)
                                feedback = "Loaded '$name'."
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(name, style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 13.sp), modifier = Modifier.weight(1f))
                        BarButton("Del", accent = Color(0xFF522328)) { store.deleteSlot(name) }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BarButton("Export File") {
                    platform.exportJsonFile("fraypad-layout.json", store.exportUnits(units)) { ok ->
                        feedback = if (ok) "Exported layout file." else "Export cancelled."
                    }
                }
                BarButton("Import File") {
                    platform.importJsonFile { raw ->
                        if (raw != null && store.importSlot("Imported", raw, units)) {
                            feedback = "Imported layout file."
                        } else if (raw != null) {
                            feedback = "Invalid layout JSON file."
                        }
                    }
                }
                BarButton("Copy JSON") {
                    platform.copyToClipboard(store.exportUnits(units))
                    feedback = "Copied JSON."
                }
                BarButton("Paste JSON") {
                    val raw = platform.readFromClipboard().orEmpty()
                    feedback = if (store.importSlot("Imported", raw, units)) {
                        "Imported from clipboard."
                    } else {
                        "Clipboard has no valid layout JSON."
                    }
                }
            }

            if (feedback.isNotEmpty()) {
                BasicText(feedback, style = TextStyle(color = Color(0xFF8AB4F8), fontSize = 12.sp))
            }
        }
    }
}
