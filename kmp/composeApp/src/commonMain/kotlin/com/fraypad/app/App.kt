package com.fraypad.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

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
    var axialDeadzone by remember {
        mutableStateOf(platform.loadSetting("axial_deadzone") == "true")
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
    var showSettings by remember { mutableStateOf(false) }
    var showSlots by remember { mutableStateOf(false) }
    var resetToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(client.isPaired) {
        platform.setLandscapeMode(client.isPaired)
    }

    LaunchedEffect(client.openSettingsRequested) {
        if (client.openSettingsRequested) {
            showSettings = true
            client.consumeOpenSettings()
        }
    }

    LaunchedEffect(showSettings, client.isPaired) {
        if ((showSettings || !client.isPaired) && !client.hasScannedLan && !client.discoveryScanning) {
            client.scanLan()
        }
    }

    LaunchedEffect(Unit) {
        if (savedServer == null || !client.isPaired) return@LaunchedEffect
        delay(1500)
        if (client.connState != ConnState.Connecting) return@LaunchedEffect
        client.scanLan()
        snapshotFlow { client.discoveryScanning }.first { !it }
        if (client.connState != ConnState.Connecting) return@LaunchedEffect
        val savedName = platform.loadSetting("server_name")
        val servers = client.discoveredServers
        val match = servers.firstOrNull { it.isPinned && !savedName.isNullOrBlank() && it.name == savedName }
            ?: servers.firstOrNull { it.isPinned }
        if (match != null && match.address != serverAddr) {
            serverAddr = match.address
            platform.saveSetting("server_addr", match.address)
            if (match.name.isNotBlank()) {
                platform.saveSetting("server_name", match.name)
            }
            client.setServer(match.address)
            client.connect()
        }
    }

    LaunchedEffect(client.kbmSupported) {
        if (!client.kbmSupported && isKbm) {
            isKbm = false
        }
    }

    LaunchedEffect(gyroSteering, gyroSensitivity, isKbm, layoutEditing) {
        platform.setGyroSensitivity(gyroSensitivity)
        if (gyroSteering && !isKbm && !layoutEditing) {
            platform.setGyroListener { steerX -> client.sendGyroLeftX(steerX) }
        } else {
            platform.setGyroListener(null)
            client.sendGyroLeftX(0f)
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
                    platform.setGyroListener { steerX -> client.sendGyroLeftX(steerX) }
                }
            },
        )
        if (savedServer != null && client.isPaired) {
            client.setServer(serverAddr)
            client.connect()
        }
        onDispose {
            platform.setLifecycleCallbacks(null, null)
            platform.setGyroListener(null)
            client.disconnect(sendBye = true)
        }
    }

    if (!client.isPaired) {
        PairingScreen(
            initialServer = serverAddr,
            pairingBusy = client.pairingBusy,
            pairingError = client.pairingError,
            supportsQrScan = platform.supportsQrScan,
            scanning = client.discoveryScanning,
            hasScanned = client.hasScannedLan,
            discoveryError = client.discoveryError,
            discoveredServers = client.discoveredServers,
            onScanLan = { client.scanLan() },
            onServerChanged = { entered ->
                val clean = entered.trim()
                if (clean.isNotEmpty()) {
                    serverAddr = clean
                    platform.saveSetting("server_addr", clean)
                }
            },
            onPairWithPin = { addr, pin ->
                val clean = addr.trim()
                if (clean.isNotEmpty()) {
                    serverAddr = clean
                    platform.saveSetting("server_addr", clean)
                    client.discoveredServers.firstOrNull { it.address == clean }?.name
                        ?.takeIf { it.isNotBlank() }
                        ?.let { platform.saveSetting("server_name", it) }
                    client.pairWithPin(clean, pin) {
                        client.connect()
                        showSettings = false
                    }
                }
            },
            onScanQr = {
                platform.scanPairingQr { raw ->
                    val qr = raw?.let { Crypto.parsePairingUri(it) } ?: return@scanPairingQr
                    serverAddr = qr.address
                    platform.saveSetting("server_addr", qr.address)
                    client.applyPairedKey(qr.address, qr.key)
                    client.connect()
                    showSettings = false
                }
            },
        )
        return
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
                        axialDeadzone = axialDeadzone,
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
                    if (client.kbmSupported) {
                        BarButton(if (isKbm) "Pad" else "KBM") {
                            client.neutralizeAll()
                            resetToken++
                            isKbm = !isKbm
                        }
                    }
                    BarButton("Settings") { showSettings = true }
                }
            }
        }

        if (showSettings) {
            SettingsOverlay(
                initialServer = serverAddr,
                isConnected = client.connState != ConnState.Disconnected,
                scanning = client.discoveryScanning,
                hasScanned = client.hasScannedLan,
                discoveryError = client.discoveryError,
                discoveredServers = client.discoveredServers,
                onScanLan = { client.scanLan() },
                digitalTriggers = digitalTriggers,
                floatingLeftStick = floatingLeftStick,
                axialDeadzone = axialDeadzone,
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
                onToggleAxialDeadzone = { enabled ->
                    axialDeadzone = enabled
                    platform.saveSetting("axial_deadzone", enabled.toString())
                },
                onToggleGyro = { enabled ->
                    gyroSteering = enabled
                    platform.saveSetting("gyro_steering", enabled.toString())
                    if (!enabled) client.sendGyroLeftX(0f)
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
                        client.discoveredServers.firstOrNull { it.address == clean }?.name
                            ?.takeIf { it.isNotBlank() }
                            ?.let { platform.saveSetting("server_name", it) }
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
                        client.discoveredServers.firstOrNull { it.address == clean }?.name
                            ?.takeIf { it.isNotBlank() }
                            ?.let { platform.saveSetting("server_name", it) }
                    }
                    client.setServer(serverAddr)
                    client.connect()
                    showSettings = false
                },
                onDisconnect = { client.disconnect(sendBye = true) },
                onUnpair = {
                    showSettings = false
                    client.unpair()
                },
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
