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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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

private val MODIFIER_CODES = setOf(
    42,  // Left Shift
    54,  // Right Shift
    29,  // Left Ctrl
    56,  // Left Alt
    125, // Super
)

private enum class ModState {
    OFF,
    ONE_SHOT,
    LOCKED,
}

private data class KeyDef(
    val label: String,
    val code: Int,
    val weight: Float = 1f,
    val isFnToggle: Boolean = false,
    val shiftLabel: String? = null,
)

private val FN_ROW_FKEYS = listOf(
    KeyDef("Esc", 1, 1.1f),
    KeyDef("F1", 59), KeyDef("F2", 60), KeyDef("F3", 61), KeyDef("F4", 62),
    KeyDef("F5", 63), KeyDef("F6", 64), KeyDef("F7", 65), KeyDef("F8", 66),
    KeyDef("F9", 67), KeyDef("F10", 68), KeyDef("F11", 87), KeyDef("F12", 88),
    KeyDef("Nav", -1, 1.2f, isFnToggle = true),
)

private val FN_ROW_NAV = listOf(
    KeyDef("Esc", 1, 1.1f),
    KeyDef("Ins", 110, 1.3f), KeyDef("Del", 111, 1.3f),
    KeyDef("Home", 102, 1.5f), KeyDef("End", 107, 1.5f),
    KeyDef("PgUp", 104, 1.5f), KeyDef("PgDn", 109, 1.5f),
    KeyDef("F1-12", -1, 1.4f, isFnToggle = true),
)

private val MAIN_QWERTY_ROWS: List<List<KeyDef>> = listOf(
    listOf(
        KeyDef("`", 41, shiftLabel = "~"), KeyDef("1", 2, shiftLabel = "!"), KeyDef("2", 3, shiftLabel = "@"),
        KeyDef("3", 4, shiftLabel = "#"), KeyDef("4", 5, shiftLabel = "$"), KeyDef("5", 6, shiftLabel = "%"),
        KeyDef("6", 7, shiftLabel = "^"), KeyDef("7", 8, shiftLabel = "&"), KeyDef("8", 9, shiftLabel = "*"),
        KeyDef("9", 10, shiftLabel = "("), KeyDef("0", 11, shiftLabel = ")"), KeyDef("-", 12, shiftLabel = "_"),
        KeyDef("=", 13, shiftLabel = "+"), KeyDef("Bksp", 14, 1.8f),
    ),
    listOf(
        KeyDef("Tab", 15, 1.4f), KeyDef("Q", 16), KeyDef("W", 17), KeyDef("E", 18),
        KeyDef("R", 19), KeyDef("T", 20), KeyDef("Y", 21), KeyDef("U", 22),
        KeyDef("I", 23), KeyDef("O", 24), KeyDef("P", 25),
        KeyDef("[", 26, shiftLabel = "{"), KeyDef("]", 27, shiftLabel = "}"),
        KeyDef("\\", 43, 1.3f, shiftLabel = "|"),
    ),
    listOf(
        KeyDef("Caps", 58, 1.65f), KeyDef("A", 30), KeyDef("S", 31), KeyDef("D", 32),
        KeyDef("F", 33), KeyDef("G", 34), KeyDef("H", 35), KeyDef("J", 36),
        KeyDef("K", 37), KeyDef("L", 38),
        KeyDef(";", 39, shiftLabel = ":"), KeyDef("'", 40, shiftLabel = "\""),
        KeyDef("Enter", 28, 2.0f),
    ),
    listOf(
        KeyDef("Shift", 42, 2.0f), KeyDef("Z", 44), KeyDef("X", 45), KeyDef("C", 46),
        KeyDef("V", 47), KeyDef("B", 48), KeyDef("N", 49), KeyDef("M", 50),
        KeyDef(",", 51, shiftLabel = "<"), KeyDef(".", 52, shiftLabel = ">"),
        KeyDef("/", 53, shiftLabel = "?"), KeyDef("Shift", 54, 2.0f),
    ),
    listOf(
        KeyDef("Ctrl", 29, 1.3f), KeyDef("Super", 125, 1.2f), KeyDef("Alt", 56, 1.2f),
        KeyDef("Space", 57, 4.6f),
        KeyDef("←", 105), KeyDef("↑", 103), KeyDef("↓", 108), KeyDef("→", 106),
    ),
)

@Composable
fun KbmView(
    client: FraypadClient,
    platform: PlatformServices,
    invertScroll: Boolean = false,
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
            invertScroll = invertScroll,
            modifier = Modifier
                .weight(0.34f)
                .fillMaxHeight(),
        )
        Spacer(Modifier.width(10.dp))
        KeyboardCanvas(
            client = client,
            platform = platform,
            modifier = Modifier
                .weight(0.66f)
                .fillMaxHeight(),
        )
    }
}

@Composable
private fun TrackpadCanvas(
    client: FraypadClient,
    platform: PlatformServices,
    invertScroll: Boolean,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val touches = remember { LinkedHashMap<PointerId, Offset>() }
    val primaryHolder = remember { Holder<PointerId?>(null) }
    val primaryTimeMs = remember { longArrayOf(0L) }
    val primaryTravel = remember { floatArrayOf(0f) }
    val secondaryTravel = remember { floatArrayOf(0f) }
    val flags = remember { booleanArrayOf(false, false) }
    val mouseAccum = remember { floatArrayOf(0f, 0f) }
    val scrollAccum = remember { floatArrayOf(0f) }

    Canvas(
        modifier = modifier.pointerInput(invertScroll) {
            awaitPointerEventScope {
                val sensitivity = 1.2f
                val scrollSens = 0.08f
                val jitterDz = 1.2f * density
                val tapMaxTravel = 14f * density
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
                                val scrollSign = if (invertScroll) 1f else -1f
                                scrollAccum[0] += delta.y * scrollSign * scrollSens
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
    val pointerKey = remember { HashMap<PointerId, KeyDef>() }
    val keyRefCount = remember { HashMap<Int, Int>() }
    val modStates = remember { HashMap<Int, ModState>() }
    val modTapCandidate = remember { HashMap<Int, Boolean>() }
    val modLastTapMs = remember { HashMap<Int, Long>() }
    var showNavStrip by remember { mutableStateOf(false) }
    var capsLockOn by remember { mutableStateOf(false) }
    var redrawTick by remember { mutableIntStateOf(0) }

    fun currentRows(): List<List<KeyDef>> =
        listOf(if (showNavStrip) FN_ROW_NAV else FN_ROW_FKEYS) + MAIN_QWERTY_ROWS

    fun rebuildLayout(w: Float, h: Float, density: Float) {
        keyRects.clear()
        if (w <= 0f || h <= 0f) return
        val rows = currentRows()
        val gap = 4f * density
        val rowCount = rows.size
        val rowH = max((h - gap * (rowCount - 1)) / rowCount, 10f)
        for (r in 0 until rowCount) {
            val row = rows[r]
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

    fun hitKey(pos: Offset): KeyDef? {
        for ((k, rect) in keyRects) {
            if (rect.contains(pos)) return k
        }
        return null
    }

    fun incKey(code: Int) {
        if (code < 0) return
        val prev = keyRefCount[code] ?: 0
        keyRefCount[code] = prev + 1
        if (prev == 0) {
            platform.hapticTap(10)
            client.sendKey(code, true)
        }
    }

    fun decKey(code: Int) {
        if (code < 0) return
        val prev = keyRefCount[code] ?: return
        if (prev <= 1) {
            keyRefCount.remove(code)
            client.sendKey(code, false)
        } else {
            keyRefCount[code] = prev - 1
        }
    }

    Canvas(
        modifier = modifier.pointerInput(showNavStrip) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    rebuildLayout(size.width.toFloat(), size.height.toFloat(), density)
                    for (change in event.changes) {
                        change.consume()
                        val id = change.id
                        val pos = change.position
                        if (change.pressed && !change.previousPressed) {
                            val key = hitKey(pos)
                            if (key != null) {
                                if (key.isFnToggle) {
                                    platform.hapticTap(10)
                                    showNavStrip = !showNavStrip
                                } else {
                                    pointerKey[id] = key
                                    if (key.code in MODIFIER_CODES) {
                                        val cur = modStates[key.code] ?: ModState.OFF
                                        if (cur == ModState.LOCKED) {
                                            modStates[key.code] = ModState.OFF
                                            modTapCandidate[key.code] = false
                                        } else {
                                            modTapCandidate[key.code] = true
                                            if (cur == ModState.OFF) {
                                                incKey(key.code)
                                            }
                                        }
                                    } else {
                                        if (key.code == 58) {
                                            capsLockOn = !capsLockOn
                                        }
                                        for (m in modTapCandidate.keys.toList()) {
                                            modTapCandidate[m] = false
                                        }
                                        incKey(key.code)
                                    }
                                    redrawTick++
                                }
                            }
                        } else if (change.pressed) {
                            val newKey = hitKey(pos)
                            val oldKey = pointerKey[id]
                            if (newKey?.code != oldKey?.code) {
                                if (oldKey != null) {
                                    if (oldKey.code in MODIFIER_CODES) {
                                        modTapCandidate.remove(oldKey.code)
                                        if ((modStates[oldKey.code] ?: ModState.OFF) == ModState.OFF) {
                                            decKey(oldKey.code)
                                        }
                                    } else {
                                        decKey(oldKey.code)
                                    }
                                }
                                if (newKey != null && !newKey.isFnToggle) {
                                    pointerKey[id] = newKey
                                    if (newKey.code in MODIFIER_CODES) {
                                        if ((modStates[newKey.code] ?: ModState.OFF) == ModState.OFF) {
                                            incKey(newKey.code)
                                        }
                                    } else {
                                        for (m in modTapCandidate.keys.toList()) {
                                            modTapCandidate[m] = false
                                        }
                                        incKey(newKey.code)
                                    }
                                } else {
                                    pointerKey.remove(id)
                                }
                                redrawTick++
                            }
                        } else {
                            val oldKey = pointerKey.remove(id)
                            if (oldKey != null) {
                                val code = oldKey.code
                                if (code in MODIFIER_CODES) {
                                    val wasTap = modTapCandidate.remove(code) == true
                                    val cur = modStates[code] ?: ModState.OFF
                                    if (wasTap) {
                                        val nowMs = platform.currentTimeMs()
                                        val isDouble = nowMs - (modLastTapMs[code] ?: 0L) <= 350L
                                        when {
                                            isDouble -> {
                                                modStates[code] = ModState.LOCKED
                                                modLastTapMs[code] = 0L
                                            }
                                            cur == ModState.ONE_SHOT -> {
                                                modStates[code] = ModState.OFF
                                                decKey(code)
                                            }
                                            else -> {
                                                modStates[code] = ModState.ONE_SHOT
                                                modLastTapMs[code] = nowMs
                                            }
                                        }
                                    } else if (cur == ModState.OFF) {
                                        decKey(code)
                                    }
                                } else {
                                    decKey(code)
                                    val toRelease = modStates.entries
                                        .filter { it.value == ModState.ONE_SHOT }
                                        .map { it.key }
                                    for (m in toRelease) {
                                        modStates[m] = ModState.OFF
                                        decKey(m)
                                    }
                                }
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
        rebuildLayout(size.width, size.height, density)
        val shiftActive = (keyRefCount[42] ?: 0) > 0 || (keyRefCount[54] ?: 0) > 0
        for ((k, rect) in keyRects) {
            val active = k.code >= 0 && (keyRefCount[k.code] ?: 0) > 0
            val modState = modStates[k.code] ?: ModState.OFF
            val isCapsActive = k.code == 58 && capsLockOn
            val bg = when {
                k.isFnToggle -> Color(0xFF1F2B3D)
                modState == ModState.LOCKED || isCapsActive -> Color(0xFF1F3D2B)
                active || modState == ModState.ONE_SHOT -> Color(0xFF2B3345)
                else -> Color(0xF0171A21)
            }
            val border = when {
                modState == ModState.LOCKED || isCapsActive -> Color(0xFF47C766)
                active || modState == ModState.ONE_SHOT -> Color(0xFF6688CC)
                else -> Color(0xD9333B4D)
            }
            drawRoundRect(bg, rect.topLeft, rect.size, CornerRadius(8f, 8f))
            drawRoundRect(border, rect.topLeft, rect.size, CornerRadius(8f, 8f), style = Stroke(1.5f))

            val fontSize = max(9f, (rect.height * 0.34f) / density).sp
            val displayLabel = if (k.label.length == 1 && k.label[0] in 'A'..'Z') {
                if (shiftActive xor capsLockOn) k.label else k.label.lowercase()
            } else {
                k.label
            }
            val primaryColor = when {
                k.shiftLabel != null && shiftActive -> Color(0xFF6B7485)
                active -> Color.White
                else -> Color(0xFFE0E7F2)
            }
            val measured = textMeasurer.measure(
                displayLabel,
                TextStyle(
                    color = primaryColor,
                    fontSize = fontSize,
                    fontWeight = FontWeight.Medium,
                ),
            )
            val yOffset = if (k.shiftLabel != null) rect.height * 0.08f else 0f
            drawText(
                measured,
                topLeft = Offset(
                    rect.center.x - measured.size.width * 0.5f,
                    rect.center.y + yOffset - measured.size.height * 0.5f,
                ),
            )

            val shiftGlyph = k.shiftLabel
            if (shiftGlyph != null) {
                val shiftSize = max(7f, (rect.height * 0.22f) / density).sp
                val shiftMeasured = textMeasurer.measure(
                    shiftGlyph,
                    TextStyle(
                        color = if (shiftActive) Color.White else Color(0xFF6B7485),
                        fontSize = shiftSize,
                        fontWeight = if (shiftActive) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                )
                val pad = 4f * density
                drawText(
                    shiftMeasured,
                    topLeft = Offset(
                        rect.right - shiftMeasured.size.width - pad,
                        rect.top + pad,
                    ),
                )
            }
        }
    }
}
