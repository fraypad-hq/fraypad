package com.fraypad.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
internal fun BarButton(
    text: String,
    accent: Color = Color(0xFF1D222E),
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val bg = if (enabled) accent else Color(0xFF151820)
    val borderCol = if (enabled) Color(0xFF333C4D) else Color(0xFF262B36)
    val textCol = if (enabled) Color(0xFFE6ECF5) else Color(0xFF5D6675)
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, borderCol, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = text,
            style = TextStyle(color = textCol, fontSize = 13.sp, fontWeight = FontWeight.Medium),
        )
    }
}

@Composable
internal fun ToggleRow(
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
internal fun RadioRow(
    label: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            label,
            style = TextStyle(color = Color(0xFFD1DAE8), fontSize = 13.sp),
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
            options.forEachIndexed { idx, opt ->
                val selected = idx == selectedIndex
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (selected) Color(0xFF28466B) else Color.Transparent)
                        .clickable { onSelect(idx) }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        opt,
                        style = TextStyle(
                            color = if (selected) Color(0xFFE6ECF5) else Color(0xFF8C98AD),
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun SliderRow(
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
