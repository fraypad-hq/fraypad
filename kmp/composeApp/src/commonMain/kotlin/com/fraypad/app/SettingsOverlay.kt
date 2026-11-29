package com.fraypad.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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

private enum class SettingsTab(val label: String) {
    CONNECTION("Server"),
    CONTROLS("Controls"),
    GYRO("Gyro"),
}

@Composable
internal fun SettingsOverlay(
    initialServer: String,
    isConnected: Boolean,
    scanning: Boolean,
    hasScanned: Boolean,
    discoveryError: String?,
    discoveredServers: List<DiscoveredServer>,
    onScanLan: () -> Unit,
    digitalTriggers: Boolean,
    floatingLeftStick: Boolean,
    axialDeadzone: Boolean,
    gyroTarget: GyroTarget,
    gyroMode: GyroMode,
    gyroStyle: GyroStyle,
    gyroSensitivityX: Float,
    gyroSensitivityY: Float,
    invertScroll: Boolean,
    onToggleDigital: (Boolean) -> Unit,
    onToggleFloatingStick: (Boolean) -> Unit,
    onToggleAxialDeadzone: (Boolean) -> Unit,
    onGyroTargetChanged: (GyroTarget) -> Unit,
    onGyroModeChanged: (GyroMode) -> Unit,
    onGyroStyleChanged: (GyroStyle) -> Unit,
    onGyroSensitivityXChanged: (Float) -> Unit,
    onGyroSensitivityYChanged: (Float) -> Unit,
    onToggleInvertScroll: (Boolean) -> Unit,
    onServerChanged: (String) -> Unit,
    onSaveAndConnect: (String) -> Unit,
    onReconnect: (String) -> Unit,
    onDisconnect: () -> Unit,
    onUnpair: () -> Unit,
    onClose: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(SettingsTab.CONNECTION) }
    var text by remember(initialServer) { mutableStateOf(initialServer) }
    var showServerPicker by remember { mutableStateOf(false) }
    var manualEntry by remember { mutableStateOf(false) }

    LaunchedEffect(discoveredServers, manualEntry) {
        if (!manualEntry && discoveredServers.size == 1) {
            text = discoveredServers.first().address
        }
    }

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
                .fillMaxWidth(0.78f)
                .widthIn(max = 440.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF151922))
                .border(1.5.dp, Color(0xFF333D52), RoundedCornerShape(14.dp))
                .clickable(enabled = false, onClick = {})
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText(
                    "Settings",
                    style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 17.sp, fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f),
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0E1118))
                        .border(1.dp, Color(0xFF333C4D), RoundedCornerShape(8.dp))
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SettingsTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (selected) Color(0xFF28466B) else Color.Transparent)
                                .clickable { activeTab = tab }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            BasicText(
                                tab.label,
                                style = TextStyle(
                                    color = if (selected) Color(0xFFE6ECF5) else Color(0xFF8C98AD),
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            )
                        }
                    }
                }
                BarButton("X", onClick = onClose)
            }

            when (activeTab) {
                SettingsTab.CONNECTION -> {
                    BasicText(
                        "Run fraypad on your PC, then scan LAN or enter its IP:port.",
                        style = TextStyle(color = Color(0xFF8C98AD), fontSize = 12.sp),
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BarButton(if (scanning) "Scanning..." else "Scan LAN", enabled = !scanning, onClick = onScanLan)
                        when {
                            scanning && discoveredServers.isEmpty() -> {
                                BasicText(
                                    "Looking for servers on LAN...",
                                    style = TextStyle(color = Color(0xFF9FB0CC), fontSize = 12.sp),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            discoveryError != null && discoveredServers.isEmpty() -> {
                                BasicText(
                                    "Scan failed: $discoveryError",
                                    style = TextStyle(color = Color(0xFFFF6666), fontSize = 12.sp),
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

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BarButton("Save & Reconnect", accent = Color(0xFF245C3B)) { onReconnect(text) }
                        BarButton("Connect", enabled = !isConnected) { onSaveAndConnect(text) }
                        BarButton("Disconnect", accent = Color(0xFF522328), enabled = isConnected, onClick = onDisconnect)
                        BarButton("Unpair", accent = Color(0xFF3D2A2E), onClick = onUnpair)
                    }
                }

                SettingsTab.CONTROLS -> {
                    ToggleRow("Floating Left Stick (snap to touch)", floatingLeftStick, onToggleFloatingStick)
                    ToggleRow("Axial Deadzone (snap cardinals)", axialDeadzone, onToggleAxialDeadzone)
                    ToggleRow("Digital LT / RT (hold = 100%)", digitalTriggers, onToggleDigital)
                    ToggleRow("Invert Trackpad Scroll", invertScroll, onToggleInvertScroll)
                }

                SettingsTab.GYRO -> {
                    RadioRow(
                        "Gyro Stick",
                        GyroTarget.entries.map { it.label },
                        gyroTarget.ordinal,
                    ) { idx ->
                        onGyroTargetChanged(GyroTarget.entries[idx])
                    }
                    if (gyroTarget != GyroTarget.NONE) {
                        RadioRow(
                            "Gyro Axes",
                            GyroMode.entries.map { it.label },
                            gyroMode.ordinal,
                        ) { idx ->
                            onGyroModeChanged(GyroMode.entries[idx])
                        }
                        RadioRow(
                            "Gyro Style",
                            GyroStyle.entries.map { it.label },
                            gyroStyle.ordinal,
                        ) { idx ->
                            onGyroStyleChanged(GyroStyle.entries[idx])
                        }
                        BasicText(
                            "Roll: tilt left/right or steering wheel • Yaw: turn flat around height axis",
                            style = TextStyle(color = Color(0xFF8C98AD), fontSize = 11.sp),
                        )
                        if (gyroMode == GyroMode.X || gyroMode == GyroMode.BOTH) {
                            SliderRow("Gyro Sensitivity X", gyroSensitivityX, 0.5f, 3.5f, onGyroSensitivityXChanged)
                        }
                        if (gyroMode == GyroMode.Y || gyroMode == GyroMode.BOTH) {
                            SliderRow("Gyro Sensitivity Y", gyroSensitivityY, 0.5f, 3.5f, onGyroSensitivityYChanged)
                        }
                    }
                }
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
                        .fillMaxWidth(0.90f)
                        .widthIn(max = 380.dp)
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
