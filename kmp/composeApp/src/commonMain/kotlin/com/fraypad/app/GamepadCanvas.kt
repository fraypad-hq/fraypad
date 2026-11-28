package com.fraypad.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private enum class PadBtn(
    val label: String,
    val code: Int,
    val accent: Color? = null,
    val isRound: Boolean = false,
) {
    LT("LT", Protocol.Codes.ABS_Z),
    LB("LB", Protocol.Codes.BTN_TL),
    RB("RB", Protocol.Codes.BTN_TR),
    RT("RT", Protocol.Codes.ABS_RZ),
    BACK("Back", Protocol.Codes.BTN_SELECT),
    XBOX("Xbox", Protocol.Codes.BTN_MODE, Color(0xFF40D973)),
    START("Start", Protocol.Codes.BTN_START),
    D_UP("▲", Protocol.Codes.ABS_HAT0Y),
    D_DOWN("▼", Protocol.Codes.ABS_HAT0Y),
    D_LEFT("◀", Protocol.Codes.ABS_HAT0X),
    D_RIGHT("▶", Protocol.Codes.ABS_HAT0X),
    A("A", Protocol.Codes.BTN_SOUTH, Color(0xFF1FD161), isRound = true),
    B("B", Protocol.Codes.BTN_EAST, Color(0xFFEB383D), isRound = true),
    X("X", Protocol.Codes.BTN_WEST, Color(0xFF33A6FA), isRound = true),
    Y("Y", Protocol.Codes.BTN_NORTH, Color(0xFFFAC71F), isRound = true),
    L3("L3", Protocol.Codes.BTN_THUMBL, isRound = true),
    R3("R3", Protocol.Codes.BTN_THUMBR, isRound = true),
}

private data class StickGeom(
    val isLeft: Boolean,
    val center: Offset,
    val radius: Float,
    val knobRadius: Float,
)

private data class StickRuntime(
    var pointerId: PointerId? = null,
    var pressPos: Offset = Offset.Zero,
    var pressTimeMs: Long = 0L,
    var travelled: Float = 0f,
    var knobOffset: Offset = Offset.Zero,
    var output: Offset = Offset.Zero,
)

private data class TriggerRuntime(
    var pointerId: PointerId? = null,
    var origin: Offset = Offset.Zero,
    var value: Float = 0f,
)

@Composable
fun GamepadCanvas(
    client: FraypadClient,
    platform: PlatformServices,
    units: List<LayoutUnitState>,
    digitalTriggers: Boolean,
    layoutEditing: Boolean,
    onLayoutChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()

    val btnRects = remember { LinkedHashMap<PadBtn, Rect>() }
    val stickGeoms = remember {
        arrayOf(
            StickGeom(true, Offset.Zero, 60f, 24f),
            StickGeom(false, Offset.Zero, 60f, 24f),
        )
    }

    val leftStick = remember { StickRuntime() }
    val rightStick = remember { StickRuntime() }
    val ltState = remember { TriggerRuntime() }
    val rtState = remember { TriggerRuntime() }

    val buttonPointers = remember { HashMap<PointerId, Set<PadBtn>>() }
    val activeButtons = remember { mutableStateMapOf<PadBtn, Boolean>() }
    var redrawTick by remember { mutableIntStateOf(0) }

    // Layout editing state
    var editDragUnit by remember { mutableStateOf<LayoutUnitState?>(null) }
    var editResizing by remember { mutableStateOf(false) }

    fun sendButtonState(btn: PadBtn, pressed: Boolean) {
        when (btn) {
            PadBtn.D_UP, PadBtn.D_DOWN -> {
                val up = activeButtons[PadBtn.D_UP] == true
                val down = activeButtons[PadBtn.D_DOWN] == true
                val y = when {
                    btn == PadBtn.D_UP && pressed -> -1
                    btn == PadBtn.D_DOWN && pressed -> 1
                    up -> -1
                    down -> 1
                    else -> 0
                }
                client.sendDpadY(y)
            }
            PadBtn.D_LEFT, PadBtn.D_RIGHT -> {
                val left = activeButtons[PadBtn.D_LEFT] == true
                val right = activeButtons[PadBtn.D_RIGHT] == true
                val x = when {
                    btn == PadBtn.D_LEFT && pressed -> -1
                    btn == PadBtn.D_RIGHT && pressed -> 1
                    left -> -1
                    right -> 1
                    else -> 0
                }
                client.sendDpadX(x)
            }
            PadBtn.LT, PadBtn.RT -> Unit
            else -> client.sendButton(btn.code, pressed)
        }
    }

    fun recomputeButtons() {
        val union = HashSet<PadBtn>()
        for (set in buttonPointers.values) {
            union.addAll(set)
        }
        for (btn in PadBtn.entries) {
            if (btn == PadBtn.LT || btn == PadBtn.RT) continue
            val was = activeButtons[btn] == true
            val now = btn in union
            if (now != was) {
                activeButtons[btn] = now
                if (now) platform.hapticTap(12)
                sendButtonState(btn, now)
            }
        }
        redrawTick++
    }

    fun updateStick(stick: StickRuntime, geom: StickGeom, pos: Offset) {
        val diff = pos - geom.center
        val dist = hypot(diff.x, diff.y)
        val clamped = if (dist > geom.radius && dist > 0f) diff * (geom.radius / dist) else diff
        val clampedDist = min(dist, geom.radius)
        stick.knobOffset = clamped
        val deadzone = 0.08f
        val normMag = if (geom.radius > 0f) clampedDist / geom.radius else 0f
        stick.output = if (normMag < deadzone || clampedDist == 0f) {
            Offset.Zero
        } else {
            val remapped = ((normMag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
            (clamped / clampedDist) * remapped
        }
        if (geom.isLeft) {
            client.sendStickLeft(stick.output.x, stick.output.y)
        } else {
            client.sendStickRight(stick.output.x, stick.output.y)
        }
        redrawTick++
    }

    fun recentreStick(stick: StickRuntime, isLeft: Boolean) {
        stick.pointerId = null
        stick.knobOffset = Offset.Zero
        stick.output = Offset.Zero
        if (isLeft) client.sendStickLeft(0f, 0f) else client.sendStickRight(0f, 0f)
        redrawTick++
    }

    fun computeLayout(w: Float, h: Float) {
        if (w <= 1f || h <= 1f) return
        val margin = h * 0.025f
        val bandH = h * 0.18f
        val triggerW = w * 0.115f
        val bumperW = w * 0.090f
        val gapTb = margin
        val topH = bandH - margin

        btnRects[PadBtn.LT] = Rect(margin, margin, margin + triggerW, margin + topH)
        btnRects[PadBtn.LB] = Rect(margin + triggerW + gapTb, margin, margin + triggerW + gapTb + bumperW, margin + topH)
        btnRects[PadBtn.RT] = Rect(w - margin - triggerW, margin, w - margin, margin + topH)
        btnRects[PadBtn.RB] = Rect(w - margin - triggerW - gapTb - bumperW, margin, w - margin - triggerW - gapTb, margin + topH)

        val menuW = h * 0.14f
        val gap = h * 0.025f
        btnRects[PadBtn.XBOX] = Rect(w * 0.5f - menuW * 0.5f, margin, w * 0.5f + menuW * 0.5f, margin + topH)
        btnRects[PadBtn.BACK] = Rect(w * 0.5f - menuW * 1.5f - gap, margin, w * 0.5f - menuW * 0.5f - gap, margin + topH)
        btnRects[PadBtn.START] = Rect(w * 0.5f + menuW * 0.5f + gap, margin, w * 0.5f + menuW * 1.5f + gap, margin + topH)

        for (u in units) {
            val size = u.pixelSize(h)
            val half = size * 0.5f
            val cx = u.centreX * w
            val cy = u.centreY * h
            when (u.key) {
                "left_stick" -> {
                    val r = max(size * 0.5f - 6f, 10f)
                    stickGeoms[0] = StickGeom(true, Offset(cx, cy), r, size * 0.19f)
                    val btnS = (size * 0.28f).coerceIn(38f, 56f)
                    btnRects[PadBtn.L3] = Rect(cx + half + 8f, cy - btnS * 0.5f, cx + half + 8f + btnS, cy + btnS * 0.5f)
                }
                "right_stick" -> {
                    val r = max(size * 0.5f - 6f, 10f)
                    stickGeoms[1] = StickGeom(false, Offset(cx, cy), r, size * 0.19f)
                    val btnS = (size * 0.28f).coerceIn(38f, 56f)
                    btnRects[PadBtn.R3] = Rect(cx - half - btnS - 8f, cy - btnS * 0.5f, cx - half - 8f, cy + btnS * 0.5f)
                }
                "dpad" -> {
                    val span = size * 1.06f
                    btnRects[PadBtn.D_UP] = Rect(cx - half, cy - span - half, cx + half, cy - span + half)
                    btnRects[PadBtn.D_DOWN] = Rect(cx - half, cy + span - half, cx + half, cy + span + half)
                    btnRects[PadBtn.D_LEFT] = Rect(cx - span - half, cy - half, cx - span + half, cy + half)
                    btnRects[PadBtn.D_RIGHT] = Rect(cx + span - half, cy - half, cx + span + half, cy + half)
                }
                "face" -> {
                    val span = size * 1.06f
                    btnRects[PadBtn.Y] = Rect(cx - half, cy - span - half, cx + half, cy - span + half)
                    btnRects[PadBtn.A] = Rect(cx - half, cy + span - half, cx + half, cy + span + half)
                    btnRects[PadBtn.X] = Rect(cx - span - half, cy - half, cx - span + half, cy + half)
                    btnRects[PadBtn.B] = Rect(cx + span - half, cy - half, cx + span + half, cy + half)
                }
            }
        }
    }

    fun unitRect(u: LayoutUnitState, w: Float, h: Float): Rect {
        val extent = if (u.key.endsWith("stick")) {
            u.pixelSize(h) * 0.5f
        } else {
            u.pixelSize(h) * (2f * 1.06f + 1f) * 0.5f
        }
        val cx = u.centreX * w
        val cy = u.centreY * h
        return Rect(cx - extent, cy - extent, cx + extent, cy + extent)
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(layoutEditing, digitalTriggers) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        computeLayout(w, h)

                        if (layoutEditing) {
                            val ch = event.changes.firstOrNull() ?: continue
                            ch.consume()
                            if (ch.pressed && !ch.previousPressed) {
                                editDragUnit = null
                                editResizing = false
                                for (u in units.reversed()) {
                                    val r = unitRect(u, w, h)
                                    val handle = Rect(r.right - 28f, r.bottom - 28f, r.right + 12f, r.bottom + 12f)
                                    if (handle.contains(ch.position)) {
                                        editDragUnit = u
                                        editResizing = true
                                        break
                                    } else if (r.contains(ch.position)) {
                                        editDragUnit = u
                                        editResizing = false
                                        break
                                    }
                                }
                            } else if (ch.pressed && editDragUnit != null) {
                                val u = editDragUnit!!
                                val delta = ch.position - ch.previousPosition
                                if (editResizing) {
                                    u.scale = (u.scale + (delta.x + delta.y) * 0.004f).coerceIn(0.6f, 1.6f)
                                } else {
                                    u.centreX = (u.centreX + delta.x / w).coerceIn(0.05f, 0.95f)
                                    u.centreY = (u.centreY + delta.y / h).coerceIn(0.05f, 0.95f)
                                }
                                redrawTick++
                            } else if (!ch.pressed && editDragUnit != null) {
                                editDragUnit = null
                                onLayoutChanged()
                                redrawTick++
                            }
                            continue
                        }

                        var needRecomputeButtons = false
                        for (change in event.changes) {
                            change.consume()
                            val id = change.id
                            val pos = change.position

                            if (change.pressed && !change.previousPressed) {
                                val overL = hypot(pos.x - stickGeoms[0].center.x, pos.y - stickGeoms[0].center.y) <= stickGeoms[0].radius + 10f
                                val overR = hypot(pos.x - stickGeoms[1].center.x, pos.y - stickGeoms[1].center.y) <= stickGeoms[1].radius + 10f

                                if (overL && leftStick.pointerId == null) {
                                    leftStick.pointerId = id
                                    leftStick.pressPos = pos
                                    leftStick.pressTimeMs = platform.currentTimeMs()
                                    leftStick.travelled = 0f
                                    platform.hapticTap(10)
                                    updateStick(leftStick, stickGeoms[0], pos)
                                } else if (overR && rightStick.pointerId == null) {
                                    rightStick.pointerId = id
                                    rightStick.pressPos = pos
                                    rightStick.pressTimeMs = platform.currentTimeMs()
                                    rightStick.travelled = 0f
                                    platform.hapticTap(10)
                                    updateStick(rightStick, stickGeoms[1], pos)
                                } else if (btnRects[PadBtn.LT]?.contains(pos) == true && ltState.pointerId == null) {
                                    ltState.pointerId = id
                                    ltState.origin = pos
                                    ltState.value = if (digitalTriggers) 1f else 0f
                                    platform.hapticTap(12)
                                    client.sendTriggerLeft(ltState.value)
                                    redrawTick++
                                } else if (btnRects[PadBtn.RT]?.contains(pos) == true && rtState.pointerId == null) {
                                    rtState.pointerId = id
                                    rtState.origin = pos
                                    rtState.value = if (digitalTriggers) 1f else 0f
                                    platform.hapticTap(12)
                                    client.sendTriggerRight(rtState.value)
                                    redrawTick++
                                } else {
                                    val hits = hitButtons(pos, btnRects)
                                    buttonPointers[id] = hits
                                    needRecomputeButtons = true
                                }
                            } else if (change.pressed) {
                                when (id) {
                                    leftStick.pointerId -> {
                                        val d = hypot(pos.x - leftStick.pressPos.x, pos.y - leftStick.pressPos.y)
                                        leftStick.travelled = max(leftStick.travelled, d)
                                        updateStick(leftStick, stickGeoms[0], pos)
                                    }
                                    rightStick.pointerId -> {
                                        val d = hypot(pos.x - rightStick.pressPos.x, pos.y - rightStick.pressPos.y)
                                        rightStick.travelled = max(rightStick.travelled, d)
                                        updateStick(rightStick, stickGeoms[1], pos)
                                    }
                                    ltState.pointerId -> {
                                        if (!digitalTriggers) {
                                            val r = btnRects[PadBtn.LT]
                                            val maxTravel = max((r?.height ?: 80f) * 2.2f, 150f)
                                            ltState.value = ((pos.y - ltState.origin.y) / maxTravel).coerceIn(0f, 1f)
                                            client.sendTriggerLeft(ltState.value)
                                            redrawTick++
                                        }
                                    }
                                    rtState.pointerId -> {
                                        if (!digitalTriggers) {
                                            val r = btnRects[PadBtn.RT]
                                            val maxTravel = max((r?.height ?: 80f) * 2.2f, 150f)
                                            rtState.value = ((pos.y - rtState.origin.y) / maxTravel).coerceIn(0f, 1f)
                                            client.sendTriggerRight(rtState.value)
                                            redrawTick++
                                        }
                                    }
                                    else -> {
                                        buttonPointers[id] = hitButtons(pos, btnRects)
                                        needRecomputeButtons = true
                                    }
                                }
                            } else {
                                when (id) {
                                    leftStick.pointerId -> {
                                        val elapsed = platform.currentTimeMs() - leftStick.pressTimeMs
                                        if (leftStick.travelled <= 20f * (stickGeoms[0].radius / 60f) && elapsed <= 300L) {
                                            platform.hapticTap(20)
                                            scope.launch {
                                                client.sendThumbLeft(true)
                                                delay(50)
                                                client.sendThumbLeft(false)
                                            }
                                        }
                                        recentreStick(leftStick, isLeft = true)
                                    }
                                    rightStick.pointerId -> {
                                        val elapsed = platform.currentTimeMs() - rightStick.pressTimeMs
                                        if (rightStick.travelled <= 20f * (stickGeoms[1].radius / 60f) && elapsed <= 300L) {
                                            platform.hapticTap(20)
                                            scope.launch {
                                                client.sendThumbRight(true)
                                                delay(50)
                                                client.sendThumbRight(false)
                                            }
                                        }
                                        recentreStick(rightStick, isLeft = false)
                                    }
                                    ltState.pointerId -> {
                                        ltState.pointerId = null
                                        ltState.value = 0f
                                        client.sendTriggerLeft(0f)
                                        redrawTick++
                                    }
                                    rtState.pointerId -> {
                                        rtState.pointerId = null
                                        rtState.value = 0f
                                        client.sendTriggerRight(0f)
                                        redrawTick++
                                    }
                                    else -> {
                                        if (buttonPointers.remove(id) != null) {
                                            needRecomputeButtons = true
                                        }
                                    }
                                }
                            }
                        }
                        if (needRecomputeButtons) {
                            recomputeButtons()
                        }
                    }
                }
            },
    ) {
        @Suppress("UNUSED_EXPRESSION")
        redrawTick
        val w = size.width
        val h = size.height
        computeLayout(w, h)

        drawStick(stickGeoms[0], leftStick)
        drawStick(stickGeoms[1], rightStick)

        for ((btn, rect) in btnRects) {
            when (btn) {
                PadBtn.LT -> drawTrigger(btn, rect, ltState.value, ltState.pointerId != null, textMeasurer, h)
                PadBtn.RT -> drawTrigger(btn, rect, rtState.value, rtState.pointerId != null, textMeasurer, h)
                else -> drawPadButton(btn, rect, activeButtons[btn] == true, textMeasurer, h)
            }
        }

        if (layoutEditing) {
            val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
            for (u in units) {
                val r = unitRect(u, w, h)
                val col = if (editDragUnit === u) Color(0xFF33B5FF) else Color(0xCC5588AA)
                drawRect(col, r.topLeft, r.size, style = Stroke(width = 2.5f, pathEffect = dash))
                drawRect(col, Offset(r.right - 22f, r.bottom - 22f), Size(22f, 22f))
                val label = textMeasurer.measure(u.label, TextStyle(color = col, fontSize = 12.sp, fontWeight = FontWeight.Medium))
                drawText(label, topLeft = Offset(r.left + 6f, r.top + 4f))
            }
        }
    }
}

private fun hitButtons(pos: Offset, rects: Map<PadBtn, Rect>): Set<PadBtn> {
    val margin = 8f
    val hits = HashSet<PadBtn>()
    for ((btn, r) in rects) {
        if (btn == PadBtn.LT || btn == PadBtn.RT) continue
        if (r.inflate(margin).contains(pos)) {
            hits.add(btn)
        }
    }
    return hits
}

private fun DrawScope.drawStick(geom: StickGeom, stick: StickRuntime) {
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

private fun DrawScope.drawTrigger(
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

private fun DrawScope.drawPadButton(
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
