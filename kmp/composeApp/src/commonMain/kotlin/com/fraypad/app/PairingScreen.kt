package com.fraypad.app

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PairingScreen(
    initialServer: String,
    pairingBusy: Boolean,
    pairingError: String?,
    supportsQrScan: Boolean,
    scanning: Boolean,
    hasScanned: Boolean,
    discoveryError: String?,
    discoveredServers: List<DiscoveredServer>,
    onScanLan: () -> Unit,
    onServerChanged: (String) -> Unit,
    onPairWithPin: (String, String) -> Unit,
    onScanQr: () -> Unit,
) {
    var text by remember(initialServer) { mutableStateOf(initialServer) }
    var pinText by remember { mutableStateOf("") }
    var manualEntry by remember { mutableStateOf(false) }
    var showServerPicker by remember { mutableStateOf(false) }

    LaunchedEffect(discoveredServers, manualEntry) {
        if (!manualEntry && discoveredServers.size == 1) {
            text = discoveredServers.first().address
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0B0D12))
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 420.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF151922))
                .border(1.5.dp, Color(0xFF333D52), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BasicText(
                    "Fraypad",
                    style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 22.sp, fontWeight = FontWeight.Bold),
                )
                BasicText(
                    "Run fraypad on your PC, then pair using the 6-digit PIN or QR code.",
                    style = TextStyle(color = Color(0xFF8C98AD), fontSize = 13.sp),
                )
            }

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
                            "Found: $label (${srv.address})",
                            style = TextStyle(color = Color(0xFF63D488), fontSize = 12.sp),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    discoveredServers.size >= 2 -> {
                        BarButton("Pick server (${discoveredServers.size})", accent = Color(0xFF28466B)) {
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

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0E1118))
                        .border(1.dp, Color(0xFF384256), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (pinText.isEmpty()) {
                        BasicText(
                            "6-digit PIN",
                            style = TextStyle(color = Color(0xFF5D6675), fontSize = 14.sp),
                        )
                    }
                    BasicTextField(
                        value = pinText,
                        onValueChange = { raw ->
                            val filtered = raw.filter { it.isDigit() }.take(6)
                            if (filtered != pinText) {
                                pinText = filtered
                                if (filtered.length == 6 && !pairingBusy) {
                                    onPairWithPin(text, filtered)
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = TextStyle(color = Color(0xFFE6ECF5), fontSize = 14.sp),
                        cursorBrush = SolidColor(Color(0xFF47C766)),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                BarButton(
                    if (pairingBusy) "Pairing..." else "Pair",
                    accent = Color(0xFF245C3B),
                    enabled = !pairingBusy && pinText.length == 6,
                ) {
                    onPairWithPin(text, pinText)
                }
            }

            if (supportsQrScan) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    BarButton("Scan QR Code", accent = Color(0xFF28466B), enabled = !pairingBusy, onClick = onScanQr)
                }
            }

            if (pairingError != null) {
                BasicText(
                    pairingError,
                    style = TextStyle(color = Color(0xFFFF6666), fontSize = 12.sp),
                )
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
                        .widthIn(max = 360.dp)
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
                                .background(Color(0xFF12161F))
                                .border(1.dp, Color(0xFF2D3748), RoundedCornerShape(8.dp))
                                .clickable {
                                    text = srv.address
                                    onServerChanged(srv.address)
                                    showServerPicker = false
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                BasicText(title, style = TextStyle(color = Color(0xFFE6ECF5), fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
                                BasicText(srv.address, style = TextStyle(color = Color(0xFF8C98AD), fontSize = 11.sp))
                            }
                            BasicText("${srv.activeSlots}/4", style = TextStyle(color = Color(0xFF63D488), fontSize = 12.sp))
                        }
                    }
                }
            }
        }
    }
}
