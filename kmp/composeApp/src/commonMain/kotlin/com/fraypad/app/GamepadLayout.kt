package com.fraypad.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerId
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

internal enum class PadBtn(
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
    D_UP("↑", Protocol.Codes.ABS_HAT0Y),
    D_DOWN("↓", Protocol.Codes.ABS_HAT0Y),
    D_LEFT("←", Protocol.Codes.ABS_HAT0X),
    D_RIGHT("→", Protocol.Codes.ABS_HAT0X),
    A("A", Protocol.Codes.BTN_SOUTH, Color(0xFF1FD161), isRound = true),
    B("B", Protocol.Codes.BTN_EAST, Color(0xFFEB383D), isRound = true),
    // In Linux input-event-codes.h, BTN_X == BTN_NORTH (0x133) and BTN_Y == BTN_WEST (0x134).
    X("X", Protocol.Codes.BTN_NORTH, Color(0xFF33A6FA), isRound = true),
    Y("Y", Protocol.Codes.BTN_WEST, Color(0xFFFAC71F), isRound = true),
    L3("L3", Protocol.Codes.BTN_THUMBL, isRound = true),
    R3("R3", Protocol.Codes.BTN_THUMBR, isRound = true),
}

internal data class StickGeom(
    val isLeft: Boolean,
    val center: Offset,
    val radius: Float,
    val knobRadius: Float,
)

internal data class StickRuntime(
    var pointerId: PointerId? = null,
    var origin: Offset? = null,
    var pressPos: Offset = Offset.Zero,
    var pressTimeMs: Long = 0L,
    var travelled: Float = 0f,
    var knobOffset: Offset = Offset.Zero,
    var output: Offset = Offset.Zero,
)

internal data class TriggerRuntime(
    var pointerId: PointerId? = null,
    var origin: Offset = Offset.Zero,
    var value: Float = 0f,
)

internal fun computePadLayout(
    w: Float,
    h: Float,
    density: Float,
    units: List<LayoutUnitState>,
    btnRects: MutableMap<PadBtn, Rect>,
    stickGeoms: Array<StickGeom>,
) {
    if (w <= 1f || h <= 1f) return

    for (u in units) {
        val size = u.pixelSize(h)
        val half = size * 0.5f
        val cx = u.centreX * w
        val cy = u.centreY * h
        when (u.key) {
            "left_shoulders" -> {
                val triggerW = size * 1.32f
                val bumperW = size * 1.03f
                val gap = size * 0.16f
                val totalW = triggerW + gap + bumperW
                val left = cx - totalW * 0.5f
                val top = cy - half
                val bottom = cy + half
                btnRects[PadBtn.LT] = Rect(left, top, left + triggerW, bottom)
                btnRects[PadBtn.LB] = Rect(left + triggerW + gap, top, left + totalW, bottom)
            }
            "right_shoulders" -> {
                val triggerW = size * 1.32f
                val bumperW = size * 1.03f
                val gap = size * 0.16f
                val totalW = triggerW + gap + bumperW
                val left = cx - totalW * 0.5f
                val top = cy - half
                val bottom = cy + half
                btnRects[PadBtn.RB] = Rect(left, top, left + bumperW, bottom)
                btnRects[PadBtn.RT] = Rect(left + bumperW + gap, top, left + totalW, bottom)
            }
            "menu" -> {
                val menuW = size * 0.90f
                val gap = size * 0.16f
                val top = cy - half
                val bottom = cy + half
                btnRects[PadBtn.XBOX] = Rect(cx - menuW * 0.5f, top, cx + menuW * 0.5f, bottom)
                btnRects[PadBtn.BACK] = Rect(cx - menuW * 1.5f - gap, top, cx - menuW * 0.5f - gap, bottom)
                btnRects[PadBtn.START] = Rect(cx + menuW * 0.5f + gap, top, cx + menuW * 1.5f + gap, bottom)
            }
            "left_stick" -> {
                val r = max(size * 0.5f - 6f * density, 10f * density)
                stickGeoms[0] = StickGeom(true, Offset(cx, cy), r, size * 0.19f)
                val btnS = max(size * 0.28f, 36f * density)
                val gapPx = 6f * density
                btnRects[PadBtn.L3] = Rect(cx + half + gapPx, cy - btnS * 0.5f, cx + half + gapPx + btnS, cy + btnS * 0.5f)
            }
            "right_stick" -> {
                val r = max(size * 0.5f - 6f * density, 10f * density)
                stickGeoms[1] = StickGeom(false, Offset(cx, cy), r, size * 0.19f)
                val btnS = max(size * 0.28f, 36f * density)
                val gapPx = 6f * density
                btnRects[PadBtn.R3] = Rect(cx - half - btnS - gapPx, cy - btnS * 0.5f, cx - half - gapPx, cy + btnS * 0.5f)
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

internal fun unitBounds(u: LayoutUnitState, w: Float, h: Float): Rect {
    val size = u.pixelSize(h)
    val (halfW, halfH) = when (u.key) {
        "left_stick", "right_stick" -> size * 0.5f to size * 0.5f
        "left_shoulders", "right_shoulders" -> size * 2.51f * 0.5f to size * 0.5f
        "menu" -> size * 3.02f * 0.5f to size * 0.5f
        else -> {
            val e = size * (2f * 1.06f + 1f) * 0.5f
            e to e
        }
    }
    val cx = u.centreX * w
    val cy = u.centreY * h
    return Rect(cx - halfW, cy - halfH, cx + halfW, cy + halfH)
}

internal val FACE_BTNS = setOf(PadBtn.A, PadBtn.B, PadBtn.X, PadBtn.Y)

private const val FACE_OUTER_RADIUS_MULT = 1.6f
private const val FACE_HYSTERESIS_RATIO = 0.85f

/**
 * Voronoi + hysteresis hit-test for the ABXY face cluster.
 *
 * Eliminates dead gaps between face buttons while requiring a pointer already
 * locked on [current] to move at least 15% closer to another button before
 * switching, preventing boundary chatter.
 */
internal fun hitFaceCluster(
    pos: Offset,
    rects: Map<PadBtn, Rect>,
    current: PadBtn?,
): PadBtn? {
    var nearest: PadBtn? = null
    var minDist = Float.MAX_VALUE
    var cutoff = 0f

    for (btn in FACE_BTNS) {
        val r = rects[btn] ?: continue
        val d = hypot(pos.x - r.center.x, pos.y - r.center.y)
        if (d < minDist) {
            minDist = d
            nearest = btn
            cutoff = r.width * 0.5f * FACE_OUTER_RADIUS_MULT
        }
    }

    if (nearest == null || minDist > cutoff) return null
    if (current == null || current == nearest) return nearest

    val currRect = rects[current] ?: return nearest
    val currDist = hypot(pos.x - currRect.center.x, pos.y - currRect.center.y)
    return if (minDist < currDist * FACE_HYSTERESIS_RATIO) nearest else current
}

internal fun hitButtons(
    pos: Offset,
    rects: Map<PadBtn, Rect>,
    density: Float,
    currentFace: PadBtn? = null,
): Set<PadBtn> {
    val margin = 8f * density
    val hits = HashSet<PadBtn>()
    for ((btn, r) in rects) {
        if (btn == PadBtn.LT || btn == PadBtn.RT || btn in FACE_BTNS) continue
        if (r.inflate(margin).contains(pos)) {
            hits.add(btn)
        }
    }
    hitFaceCluster(pos, rects, currentFace)?.let { hits.add(it) }
    return hits
}

internal fun followStickOrigin(
    origin: Offset,
    pos: Offset,
    radius: Float,
    minX: Float,
    maxX: Float,
    minY: Float,
    maxY: Float,
): Offset {
    val dx = pos.x - origin.x
    val dy = pos.y - origin.y
    val dist = hypot(dx, dy)
    if (dist <= radius || dist <= 0f) return origin
    val scale = radius / dist
    return Offset(
        (pos.x - dx * scale).coerceIn(minX, maxX),
        (pos.y - dy * scale).coerceIn(minY, maxY),
    )
}

private const val AXIAL_PRIMARY_MIN = 0.55f
private const val AXIAL_CROSS_MAX = 0.25f

internal fun applyAxialDeadzone(output: Offset): Offset {
    val ax = abs(output.x)
    val ay = abs(output.y)
    return when {
        ay > AXIAL_PRIMARY_MIN && ax < AXIAL_CROSS_MAX -> Offset(0f, output.y)
        ax > AXIAL_PRIMARY_MIN && ay < AXIAL_CROSS_MAX -> Offset(output.x, 0f)
        else -> output
    }
}
