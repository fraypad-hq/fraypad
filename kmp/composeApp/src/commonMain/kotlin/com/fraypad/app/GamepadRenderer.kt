package com.fraypad.app

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal fun DrawScope.drawStick(geom: StickGeom, stick: StickRuntime) {
    drawCircle(Color(0xEB14171F), geom.radius, geom.center)
    drawCircle(Color(0xD9333B4D), geom.radius, geom.center, style = Stroke(2f))
    drawCircle(Color(0x663D475C), geom.radius * 0.08f, geom.center, style = Stroke(1f))

    val knobCenter = geom.center + stick.knobOffset
    if (stick.knobOffset.getDistanceSquared() > 4f) {
        drawLine(Color(0x5919A659), geom.center, knobCenter, strokeWidth = 2f)
    }
    drawCircle(Color(0xFA212633), geom.knobRadius, knobCenter)
    drawCircle(Color(0xE6525E7A), geom.knobRadius, knobCenter, style = Stroke(2f))

    val innerR = geom.knobRadius * 0.55f
    val innerCol = if (stick.output.getDistanceSquared() > 0.01f) Color(0xB319A659) else Color(0xE62E3647)
    drawCircle(Color(0xFF14171F), innerR, knobCenter)
    drawCircle(innerCol, innerR, knobCenter, style = Stroke(1.5f))
}

internal fun DrawScope.drawTrigger(
    btn: PadBtn,
    rect: Rect,
    value: Float,
    pressed: Boolean,
    textMeasurer: TextMeasurer,
    canvasH: Float,
) {
    val bg = if (pressed) Color(0xFF212633) else Color(0xF0171A21)
    val border = if (pressed) Color(0xFF47C766) else Color(0xD9333B4D)
    drawRoundRect(bg, rect.topLeft, rect.size, CornerRadius(12f, 12f))
    drawRoundRect(border, rect.topLeft, rect.size, CornerRadius(12f, 12f), style = Stroke(2f))

    if (value > 0f) {
        val fillH = (rect.height - 4f) * value
        val fillTop = rect.bottom - 2f - fillH
        drawRoundRect(
            Color(0x730FA652),
            Offset(rect.left + 2f, fillTop),
            Size(rect.width - 4f, fillH),
            CornerRadius(8f, 8f),
        )
    }

    val fontSize = max(11f, (canvasH * 0.048f) / density).sp
    val labelText = if (value >= 0.05f) "${btn.label}\n${(value * 100f).roundToInt()}%" else btn.label
    val measured = textMeasurer.measure(
        labelText,
        TextStyle(color = Color(0xFFE6ECF5), fontSize = fontSize, fontWeight = FontWeight.SemiBold),
    )
    drawText(
        measured,
        topLeft = Offset(
            rect.center.x - measured.size.width * 0.5f,
            rect.center.y - measured.size.height * 0.5f,
        ),
    )
}

internal fun DrawScope.drawPadButton(
    btn: PadBtn,
    rect: Rect,
    pressed: Boolean,
    textMeasurer: TextMeasurer,
    canvasH: Float,
) {
    val accent = btn.accent
    val bg = when {
        pressed && accent != null -> Color(accent.red * 0.25f, accent.green * 0.25f, accent.blue * 0.25f, 0.98f)
        pressed -> Color(0xFF282E3D)
        else -> Color(0xF0171A21)
    }
    val border = when {
        pressed && accent != null -> accent
        pressed -> Color(0xFF6688CC)
        accent != null -> accent.copy(alpha = 0.40f)
        else -> Color(0xD9333B4D)
    }

    if (btn.isRound) {
        val r = min(rect.width, rect.height) * 0.5f * if (pressed) 0.93f else 1f
        drawCircle(bg, r, rect.center)
        drawCircle(border, r, rect.center, style = Stroke(if (pressed) 3f else 2f))
    } else {
        val corner = CornerRadius(10f, 10f)
        drawRoundRect(bg, rect.topLeft, rect.size, corner)
        drawRoundRect(border, rect.topLeft, rect.size, corner, style = Stroke(if (pressed) 3f else 1.8f))
    }

    val textColor = when {
        pressed -> Color.White
        accent != null -> accent
        else -> Color(0xFFE6ECF5)
    }
    val fontSize = if (btn.isRound && btn.accent != null) {
        max(13f, (canvasH * 0.068f) / density).sp
    } else {
        max(10f, (canvasH * 0.042f) / density).sp
    }
    val measured = textMeasurer.measure(
        btn.label,
        TextStyle(color = textColor, fontSize = fontSize, fontWeight = FontWeight.SemiBold),
    )
    drawText(
        measured,
        topLeft = Offset(
            rect.center.x - measured.size.width * 0.5f,
            rect.center.y - measured.size.height * 0.5f,
        ),
    )
}
