package com.fraypad.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerId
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
    val extent = if (u.key.endsWith("stick")) {
        u.pixelSize(h) * 0.5f
    } else {
        u.pixelSize(h) * (2f * 1.06f + 1f) * 0.5f
    }
    val cx = u.centreX * w
    val cy = u.centreY * h
    return Rect(cx - extent, cy - extent, cx + extent, cy + extent)
}

internal fun hitButtons(pos: Offset, rects: Map<PadBtn, Rect>, density: Float): Set<PadBtn> {
    val margin = 8f * density
    val hits = HashSet<PadBtn>()
    for ((btn, r) in rects) {
        if (btn == PadBtn.LT || btn == PadBtn.RT) continue
        if (r.inflate(margin).contains(pos)) {
            hits.add(btn)
        }
    }
    return hits
}
