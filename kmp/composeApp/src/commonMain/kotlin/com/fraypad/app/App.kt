package com.fraypad.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    var isKbm by remember { mutableStateOf(false) }
    var layoutEditing by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(savedServer == null) }
    var showSlots by remember { mutableStateOf(false) }

    LaunchedEffect(client.openSettingsRequested) {
        if (client.openSettingsRequested) {
            showSettings = true
            client.consumeOpenSettings()
        }
    }

    DisposableEffect(Unit) {
        if (savedServer != null) {
            client.setServer(serverAddr)
            client.connect()
        }
        onDispose {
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
                    KbmView(client = client, platform = platform)
                } else {
                    GamepadCanvas(
                        client = client,
                        platform = platform,
                        units = units,
                        digitalTriggers = digitalTriggers,
                        layoutEditing = layoutEditing,
                        onLayoutChanged = { store.saveActive(units) },
                    )
                }
            }

            // Bottom status & control bar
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
                    if (!isKbm) {
                        BarButton("Layout") { layoutEditing = true }
                    }
                    BarButton(if (isKbm) "Pad" else "KBM") {
                        isKbm = !isKbm
                    }
                    BarButton("Settings") { showSettings = true }
                }
            }
        }

        if (showSettings) {
            SettingsOverlay(
                initialServer = serverAddr,
                digitalTriggers = digitalTriggers,
                onToggleDigital = { enabled ->
                    digitalTriggers = enabled
                    platform.saveSetting("digital_triggers", enabled.toString())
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
                onReconnect = {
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
private fun SettingsOverlay(
    initialServer: String,
    digitalTriggers: Boolean,
    onToggleDigital: (Boolean) -> Unit,
    onSaveAndConnect: (String) -> Unit,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf(initialServer) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .clickable(onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(440.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF151922))
                .border(1.5.dp, Color(0xFF333D52), RoundedCornerShape(14.dp))
                .clickable(enabled = false, onClick = {})
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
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
                "Run fraypad on your PC, then enter its IP:port.",
                style = TextStyle(color = Color(0xFF8C98AD), fontSize = 12.sp),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0E1118))
                    .border(1.dp, Color(0xFF384256), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color(0xFFE6ECF5), fontSize = 14.sp),
                    cursorBrush = SolidColor(Color(0xFF47C766)),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF10131B))
                    .clickable { onToggleDigital(!digitalTriggers) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    "Digital LT / RT (hold = 100%)",
                    style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 13.sp),
                    modifier = Modifier.weight(1f),
                )
                Box(
                    modifier = Modifier
                        .width(42.dp)
                        .height(22.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (digitalTriggers) Color(0xFF2EA043) else Color(0xFF30363D))
                        .padding(2.dp),
                    contentAlignment = if (digitalTriggers) Alignment.CenterEnd else Alignment.CenterStart,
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

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BarButton("Save & Connect", accent = Color(0xFF245C3B)) { onSaveAndConnect(text) }
                BarButton("Reconnect", onClick = onReconnect)
                BarButton("Disconnect", accent = Color(0xFF522328), onClick = onDisconnect)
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
                .width(460.dp)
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
                    .height(120.dp)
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
                BarButton("Copy JSON") {
                    platform.copyToClipboard(store.exportUnits(units))
                    feedback = "Copied layout JSON."
                }
                BarButton("Import JSON") {
                    val raw = platform.readFromClipboard().orEmpty()
                    if (store.importSlot("Imported", raw, units)) {
                        feedback = "Imported layout."
                    } else {
                        feedback = "Clipboard has no valid layout JSON."
                    }
                }
            }

            if (feedback.isNotEmpty()) {
                BasicText(feedback, style = TextStyle(color = Color(0xFF8AB4F8), fontSize = 12.sp))
            }
        }
    }
}
