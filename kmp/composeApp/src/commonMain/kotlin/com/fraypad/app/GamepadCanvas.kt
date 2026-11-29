package com.fraypad.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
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

@Composable
fun GamepadCanvas(
    client: FraypadClient,
    platform: PlatformServices,
    units: List<LayoutUnitState>,
    digitalTriggers: Boolean,
    floatingLeftStick: Boolean,
    axialDeadzone: Boolean,
    layoutEditing: Boolean,
    resetToken: Int,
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

    var editDragUnit by remember { mutableStateOf<LayoutUnitState?>(null) }
    var editResizing by remember { mutableStateOf(false) }

    LaunchedEffect(resetToken) {
        leftStick.pointerId = null
        leftStick.origin = null
        leftStick.knobOffset = Offset.Zero
        leftStick.output = Offset.Zero
        rightStick.pointerId = null
        rightStick.origin = null
        rightStick.knobOffset = Offset.Zero
        rightStick.output = Offset.Zero
        ltState.pointerId = null
        ltState.value = 0f
        rtState.pointerId = null
        rtState.value = 0f
        buttonPointers.clear()
        activeButtons.clear()
        redrawTick++
    }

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

    fun updateStick(stick: StickRuntime, geom: StickGeom, pos: Offset, canvasW: Float, canvasH: Float) {
        var origin = stick.origin ?: geom.center
        if (geom.isLeft && floatingLeftStick) {
            origin = followStickOrigin(
                origin = origin,
                pos = pos,
                radius = geom.radius,
                minX = geom.radius * 0.5f,
                maxX = max(geom.radius * 0.5f, canvasW * 0.48f),
                minY = canvasH * 0.22f,
                maxY = max(canvasH * 0.22f, canvasH - geom.radius * 0.5f),
            )
            stick.origin = origin
        }
        val diff = pos - origin
        val dist = hypot(diff.x, diff.y)
        val clamped = if (dist > geom.radius && dist > 0f) diff * (geom.radius / dist) else diff
        val clampedDist = min(dist, geom.radius)
        stick.knobOffset = clamped
        val deadzone = 0.08f
        val normMag = if (geom.radius > 0f) clampedDist / geom.radius else 0f
        val rawOutput = if (normMag < deadzone || clampedDist == 0f) {
            Offset.Zero
        } else {
            val remapped = ((normMag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f)
            (clamped / clampedDist) * remapped
        }
        stick.output = if (axialDeadzone) applyAxialDeadzone(rawOutput) else rawOutput
        if (geom.isLeft) {
            client.sendStickLeft(stick.output.x, stick.output.y)
        } else {
            client.sendStickRight(stick.output.x, stick.output.y)
        }
        redrawTick++
    }

    fun recentreStick(stick: StickRuntime, isLeft: Boolean) {
        stick.pointerId = null
        stick.origin = null
        stick.knobOffset = Offset.Zero
        stick.output = Offset.Zero
        if (isLeft) client.sendStickLeft(0f, 0f) else client.sendStickRight(0f, 0f)
        redrawTick++
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .padSystemGestureExclusion()
            .pointerInput(layoutEditing, digitalTriggers, floatingLeftStick, axialDeadzone) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        computePadLayout(w, h, density, units, btnRects, stickGeoms)

                        if (layoutEditing) {
                            val ch = event.changes.firstOrNull() ?: continue
                            ch.consume()
                            val handleHit = 28f * density
                            if (ch.pressed && !ch.previousPressed) {
                                editDragUnit = null
                                editResizing = false
                                for (u in units.reversed()) {
                                    val r = unitBounds(u, w, h)
                                    val handle = Rect(r.right - handleHit, r.bottom - handleHit, r.right + 12f * density, r.bottom + 12f * density)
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
                            } else {
                                val dragUnit = editDragUnit
                                if (ch.pressed && dragUnit != null) {
                                    val delta = ch.position - ch.previousPosition
                                    if (editResizing) {
                                        dragUnit.scale = (dragUnit.scale + (delta.x + delta.y) * (0.004f / density)).coerceIn(0.6f, 1.6f)
                                    } else {
                                        dragUnit.centreX = (dragUnit.centreX + delta.x / w).coerceIn(0.05f, 0.95f)
                                        dragUnit.centreY = (dragUnit.centreY + delta.y / h).coerceIn(0.05f, 0.95f)
                                    }
                                    redrawTick++
                                } else if (!ch.pressed && dragUnit != null) {
                                    editDragUnit = null
                                    onLayoutChanged()
                                    redrawTick++
                                }
                            }
                            continue
                        }

                        var needRecomputeButtons = false
                        val stickCaptureMargin = 20f * density
                        val tapMaxTravel = 16f * density
                        val minTriggerTravel = 48f * density

                        for (change in event.changes) {
                            change.consume()
                            val id = change.id
                            val pos = change.position

                            if (change.pressed && !change.previousPressed) {
                                val hits = hitButtons(pos, btnRects, density)
                                val overLt = btnRects[PadBtn.LT]?.contains(pos) == true
                                val overRt = btnRects[PadBtn.RT]?.contains(pos) == true
                                val overL = PadBtn.L3 !in hits && hypot(pos.x - stickGeoms[0].center.x, pos.y - stickGeoms[0].center.y) <= stickGeoms[0].radius + stickCaptureMargin
                                val overR = PadBtn.R3 !in hits && hypot(pos.x - stickGeoms[1].center.x, pos.y - stickGeoms[1].center.y) <= stickGeoms[1].radius + stickCaptureMargin
                                val inLeftZone = floatingLeftStick && pos.x < w * 0.48f && pos.y > h * 0.18f && hits.isEmpty() && !overLt

                                if ((overL || inLeftZone) && leftStick.pointerId == null) {
                                    leftStick.pointerId = id
                                    leftStick.origin = if (floatingLeftStick && !overL) {
                                        Offset(
                                            pos.x.coerceIn(stickGeoms[0].radius * 0.5f, w * 0.48f),
                                            pos.y.coerceIn(h * 0.22f, h - stickGeoms[0].radius * 0.5f),
                                        )
                                    } else {
                                        stickGeoms[0].center
                                    }
                                    leftStick.pressPos = pos
                                    leftStick.pressTimeMs = platform.currentTimeMs()
                                    leftStick.travelled = 0f
                                    platform.hapticTap(10)
                                    updateStick(leftStick, stickGeoms[0], pos, w, h)
                                } else if (overR && rightStick.pointerId == null) {
                                    rightStick.pointerId = id
                                    rightStick.origin = stickGeoms[1].center
                                    rightStick.pressPos = pos
                                    rightStick.pressTimeMs = platform.currentTimeMs()
                                    rightStick.travelled = 0f
                                    platform.hapticTap(10)
                                    updateStick(rightStick, stickGeoms[1], pos, w, h)
                                } else if (overLt && ltState.pointerId == null) {
                                    ltState.pointerId = id
                                    ltState.origin = pos
                                    ltState.value = if (digitalTriggers) 1f else 0f
                                    platform.hapticTap(12)
                                    client.sendTriggerLeft(ltState.value)
                                    redrawTick++
                                } else if (overRt && rtState.pointerId == null) {
                                    rtState.pointerId = id
                                    rtState.origin = pos
                                    rtState.value = if (digitalTriggers) 1f else 0f
                                    platform.hapticTap(12)
                                    client.sendTriggerRight(rtState.value)
                                    redrawTick++
                                } else {
                                    buttonPointers[id] = hits
                                    needRecomputeButtons = true
                                }
                            } else if (change.pressed) {
                                when (id) {
                                    leftStick.pointerId -> {
                                        val d = hypot(pos.x - leftStick.pressPos.x, pos.y - leftStick.pressPos.y)
                                        leftStick.travelled = max(leftStick.travelled, d)
                                        updateStick(leftStick, stickGeoms[0], pos, w, h)
                                    }
                                    rightStick.pointerId -> {
                                        val d = hypot(pos.x - rightStick.pressPos.x, pos.y - rightStick.pressPos.y)
                                        rightStick.travelled = max(rightStick.travelled, d)
                                        updateStick(rightStick, stickGeoms[1], pos, w, h)
                                    }
                                    ltState.pointerId -> {
                                        if (!digitalTriggers) {
                                            val r = btnRects[PadBtn.LT]
                                            val maxTravel = max((r?.height ?: 80f) * 0.9f, minTriggerTravel)
                                            ltState.value = ((pos.y - ltState.origin.y) / maxTravel).coerceIn(0f, 1f)
                                            client.sendTriggerLeft(ltState.value)
                                            redrawTick++
                                        }
                                    }
                                    rtState.pointerId -> {
                                        if (!digitalTriggers) {
                                            val r = btnRects[PadBtn.RT]
                                            val maxTravel = max((r?.height ?: 80f) * 0.9f, minTriggerTravel)
                                            rtState.value = ((pos.y - rtState.origin.y) / maxTravel).coerceIn(0f, 1f)
                                            client.sendTriggerRight(rtState.value)
                                            redrawTick++
                                        }
                                    }
                                    else -> {
                                        val prevFace = buttonPointers[id]?.firstOrNull { it in FACE_BTNS }
                                        buttonPointers[id] = hitButtons(pos, btnRects, density, currentFace = prevFace)
                                        needRecomputeButtons = true
                                    }
                                }
                            } else {
                                when (id) {
                                    leftStick.pointerId -> {
                                        val elapsed = platform.currentTimeMs() - leftStick.pressTimeMs
                                        if (leftStick.travelled <= tapMaxTravel && elapsed <= 300L) {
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
                                        if (rightStick.travelled <= tapMaxTravel && elapsed <= 300L) {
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
        computePadLayout(w, h, density, units, btnRects, stickGeoms)

        val lGeom = leftStick.origin?.let { stickGeoms[0].copy(center = it) } ?: stickGeoms[0]
        drawStick(lGeom, leftStick)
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
                val r = unitBounds(u, w, h)
                val col = if (editDragUnit === u) Color(0xFF33B5FF) else Color(0xCC5588AA)
                drawRect(col, r.topLeft, r.size, style = Stroke(width = 2.5f, pathEffect = dash))
                drawRect(col, Offset(r.right - 22f, r.bottom - 22f), Size(22f, 22f))
                val label = textMeasurer.measure(u.label, TextStyle(color = col, fontSize = 12.sp, fontWeight = FontWeight.Medium))
                drawText(label, topLeft = Offset(r.left + 6f, r.top + 4f))
            }
        }
    }
}
