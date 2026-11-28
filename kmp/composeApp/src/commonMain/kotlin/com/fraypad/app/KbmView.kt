package com.fraypad.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.max

private data class KeyDef(val label: String, val code: Int, val weight: Float = 1f)

private val KEYBOARD_ROWS: List<List<KeyDef>> = listOf(
    listOf(
        KeyDef("1", 2), KeyDef("2", 3), KeyDef("3", 4), KeyDef("4", 5), KeyDef("5", 6),
        KeyDef("6", 7), KeyDef("7", 8), KeyDef("8", 9), KeyDef("9", 10), KeyDef("0", 11),
        KeyDef("-", 12), KeyDef("=", 13), KeyDef("Bksp", 14, 1.5f),
    ),
    listOf(
        KeyDef("Tab", 15, 1.25f), KeyDef("Q", 16), KeyDef("W", 17), KeyDef("E", 18),
        KeyDef("R", 19), KeyDef("T", 20), KeyDef("Y", 21), KeyDef("U", 22),
        KeyDef("I", 23), KeyDef("O", 24), KeyDef("P", 25), KeyDef("[", 26), KeyDef("]", 27),
    ),
    listOf(
        KeyDef("Esc", 1), KeyDef("A", 30), KeyDef("S", 31), KeyDef("D", 32),
        KeyDef("F", 33), KeyDef("G", 34), KeyDef("H", 35), KeyDef("J", 36),
        KeyDef("K", 37), KeyDef("L", 38), KeyDef(";", 39), KeyDef("'", 40),
        KeyDef("\\", 43, 1.2f), KeyDef("Enter", 28, 1.8f),
    ),
    listOf(
        KeyDef("Shift", 42, 1.4f), KeyDef("Z", 44), KeyDef("X", 45), KeyDef("C", 46),
        KeyDef("V", 47), KeyDef("B", 48), KeyDef("N", 49), KeyDef("M", 50),
        KeyDef(",", 51), KeyDef(".", 52), KeyDef("/", 53), KeyDef("Shift", 54, 1.4f),
    ),
    listOf(
        KeyDef("Ctrl", 29, 1.4f), KeyDef("Alt", 56, 1.2f), KeyDef("Space", 57, 4.5f),
        KeyDef("◀", 105), KeyDef("▲", 103), KeyDef("▼", 108), KeyDef("▶", 106),
    ),
)

@Composable
fun KbmView(
    client: FraypadClient,
    platform: PlatformServices,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        TrackpadCanvas(
            client = client,
            platform = platform,
            modifier = Modifier
                .weight(0.38f)
                .fillMaxHeight(),
        )
        Spacer(Modifier.width(10.dp))
        KeyboardCanvas(
            client = client,
            platform = platform,
            modifier = Modifier
                .weight(0.62f)
                .fillMaxHeight(),
        )
    }
}

@Composable
private fun TrackpadCanvas(
    client: FraypadClient,
    platform: PlatformServices,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val touches = remember { LinkedHashMap<PointerId, Offset>() }
    val primaryHolder = remember { Holder<PointerId?>(null) }
    var primaryTimeMs = remember { longArrayOf(0L) }
    var primaryTravel = remember { floatArrayOf(0f) }
    var secondaryTravel = remember { floatArrayOf(0f) }
    var flags = remember { booleanArrayOf(false, false) } // [dragging, scrolling]
    var mouseAccum = remember { floatArrayOf(0f, 0f) }
    var scrollAccum = remember { floatArrayOf(0f) }

    Canvas(
        modifier = modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                val sensitivity = 1.2f
                val scrollSens = 0.08f
                val jitterDz = 1.2f
                val tapMaxTravel = 14f
                val tapMaxMs = 280L

                while (true) {
                    val event = awaitPointerEvent()
                    for (change in event.changes) {
                        change.consume()
                        val id = change.id
                        val pos = change.position

                        if (change.pressed && !change.previousPressed) {
                            touches[id] = pos
                            if (touches.size == 1) {
                                primaryHolder.value = id
                                primaryTimeMs[0] = platform.currentTimeMs()
                                primaryTravel[0] = 0f
                                flags[0] = false
                                flags[1] = false
                            } else if (touches.size == 2) {
                                secondaryTravel[0] = 0f
                            }
                        } else if (change.pressed) {
                            val prev = touches[id] ?: continue
                            val delta = pos - prev
                            val dist = hypot(delta.x, delta.y)
                            if (dist < jitterDz) continue
                            touches[id] = pos

                            if (touches.size >= 2) {
                                secondaryTravel[0] += dist
                                if (secondaryTravel[0] > tapMaxTravel) {
                                    flags[1] = true
                                }
                                scrollAccum[0] += -delta.y * scrollSens
                                val steps = scrollAccum[0].toInt()
                                if (steps != 0) {
                                    client.sendScroll(steps, 0)
                                    scrollAccum[0] -= steps
                                }
                            } else if (id == primaryHolder.value) {
                                primaryTravel[0] += dist
                                if (!flags[0] && primaryTravel[0] > tapMaxTravel) {
                                    flags[0] = true
                                }
                                if (flags[0]) {
                                    mouseAccum[0] += delta.x * sensitivity
                                    mouseAccum[1] += delta.y * sensitivity
                                    val mx = mouseAccum[0].toInt()
                                    val my = mouseAccum[1].toInt()
                                    if (mx != 0 || my != 0) {
                                        client.sendMouseMove(mx, my)
                                        mouseAccum[0] -= mx
                                        mouseAccum[1] -= my
                                    }
                                }
                            }
                        } else {
                            val elapsed = platform.currentTimeMs() - primaryTimeMs[0]
                            if (touches.size == 2 && !flags[1] && !flags[0] &&
                                primaryTravel[0] <= tapMaxTravel && secondaryTravel[0] <= tapMaxTravel && elapsed <= tapMaxMs
                            ) {
                                platform.hapticTap(16)
                                client.sendMouseButton(Protocol.Codes.BTN_RIGHT, true)
                                client.sendMouseButton(Protocol.Codes.BTN_RIGHT, false)
                            } else if (id == primaryHolder.value && !flags[0] && !flags[1] && touches.size == 1 &&
                                primaryTravel[0] <= tapMaxTravel && elapsed <= tapMaxMs
                            ) {
                                platform.hapticTap(12)
                                client.sendMouseButton(Protocol.Codes.BTN_LEFT, true)
                                client.sendMouseButton(Protocol.Codes.BTN_LEFT, false)
                            }
                            touches.remove(id)
                            if (touches.isEmpty()) {
                                primaryHolder.value = null
                                flags[0] = false
                                flags[1] = false
                                mouseAccum[0] = 0f
                                mouseAccum[1] = 0f
                                scrollAccum[0] = 0f
                            }
                        }
                    }
                }
            }
        },
    ) {
        drawRoundRect(Color(0xEB14171F), Offset.Zero, size, CornerRadius(12f, 12f))
        drawRoundRect(Color(0xD9333D52), Offset.Zero, size, CornerRadius(12f, 12f), style = Stroke(2f))
        val title = textMeasurer.measure("Trackpad", TextStyle(color = Color(0xFFD9E6F5), fontSize = 14.sp, fontWeight = FontWeight.SemiBold))
        drawText(title, topLeft = Offset(16f, 14f))
    }
}

private class Holder<T>(var value: T)

@Composable
private fun KeyboardCanvas(
    client: FraypadClient,
    platform: PlatformServices,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val keyRects = remember { ArrayList<Pair<KeyDef, Rect>>() }
    val pointerKey = remember { HashMap<PointerId, Int>() }
    val keyRefCount = remember { HashMap<Int, Int>() }
    var redrawTick by remember { mutableIntStateOf(0) }

    fun rebuildLayout(w: Float, h: Float) {
        keyRects.clear()
        if (w <= 0f || h <= 0f) return
        val gap = 6f
        val rowCount = KEYBOARD_ROWS.size
        val rowH = max((h - gap * (rowCount - 1)) / rowCount, 10f)
        for (r in 0 until rowCount) {
            val row = KEYBOARD_ROWS[r]
            var totalWeight = 0f
            for (k in row) totalWeight += k.weight
            val availW = max(w - gap * (row.size - 1), 10f)
            val unitW = availW / totalWeight
            var x = 0f
            val y = r * (rowH + gap)
            for (k in row) {
                val kw = unitW * k.weight
                keyRects.add(k to Rect(x, y, x + kw, y + rowH))
                x += kw + gap
            }
        }
    }

    fun hitKey(pos: Offset): Int? {
        for ((k, rect) in keyRects) {
            if (rect.contains(pos)) return k.code
        }
        return null
    }

    fun incKey(code: Int) {
        val prev = keyRefCount[code] ?: 0
        keyRefCount[code] = prev + 1
        if (prev == 0) {
            platform.hapticTap(10)
            client.sendKey(code, true)
        }
    }

    fun decKey(code: Int) {
        val prev = keyRefCount[code] ?: return
        if (prev <= 1) {
            keyRefCount.remove(code)
            client.sendKey(code, false)
        } else {
            keyRefCount[code] = prev - 1
        }
    }

    Canvas(
        modifier = modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    rebuildLayout(size.width.toFloat(), size.height.toFloat())
                    for (change in event.changes) {
                        change.consume()
                        val id = change.id
                        val pos = change.position
                        if (change.pressed && !change.previousPressed) {
                            val code = hitKey(pos)
                            if (code != null) {
                                pointerKey[id] = code
                                incKey(code)
                                redrawTick++
                            }
                        } else if (change.pressed) {
                            val newCode = hitKey(pos)
                            val oldCode = pointerKey[id]
                            if (newCode != oldCode) {
                                if (oldCode != null) decKey(oldCode)
                                if (newCode != null) {
                                    pointerKey[id] = newCode
                                    incKey(newCode)
                                } else {
                                    pointerKey.remove(id)
                                }
                                redrawTick++
                            }
                        } else {
                            val oldCode = pointerKey.remove(id)
                            if (oldCode != null) {
                                decKey(oldCode)
                                redrawTick++
                            }
                        }
                    }
                }
            }
        },
    ) {
        @Suppress("UNUSED_EXPRESSION")
        redrawTick
        rebuildLayout(size.width, size.height)
        for ((k, rect) in keyRects) {
            val active = (keyRefCount[k.code] ?: 0) > 0
            val bg = if (active) Color(0xFF2B3345) else Color(0xF0171A21)
            val border = if (active) Color(0xFF6688CC) else Color(0xD9333B4D)
            drawRoundRect(bg, rect.topLeft, rect.size, CornerRadius(8f, 8f))
            drawRoundRect(border, rect.topLeft, rect.size, CornerRadius(8f, 8f), style = Stroke(1.5f))
            val fontSize = max(10f, (rect.height * 0.36f) / density).sp
            val measured = textMeasurer.measure(
                k.label,
                TextStyle(
                    color = if (active) Color.White else Color(0xFFE0E7F2),
                    fontSize = fontSize,
                    fontWeight = FontWeight.Medium,
                ),
            )
            drawText(
                measured,
                topLeft = Offset(
                    rect.center.x - measured.size.width * 0.5f,
                    rect.center.y - measured.size.height * 0.5f,
                ),
            )
        }
    }
}
