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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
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
internal fun LayoutSlotsOverlay(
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
