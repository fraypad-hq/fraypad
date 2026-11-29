package com.fraypad.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TouchInputTest {
    private fun sampleFaceRects(): Map<PadBtn, Rect> {
        val rects = LinkedHashMap<PadBtn, Rect>()
        val stickGeoms = arrayOf(
            StickGeom(true, Offset.Zero, 60f, 24f),
            StickGeom(false, Offset.Zero, 60f, 24f),
        )
        computePadLayout(
            w = 1920f,
            h = 1080f,
            density = 3f,
            units = LayoutDefaults.createDefaultUnits(),
            btnRects = rects,
            stickGeoms = stickGeoms,
        )
        return rects
    }

    @Test
    fun voronoiSnapsGapBetweenFaceButtonsToNearest() {
        val rects = sampleFaceRects()
        val aCenter = rects.getValue(PadBtn.A).center
        val xCenter = rects.getValue(PadBtn.X).center
        // Midpoint biased slightly toward A (outside A's visual rect, inside diamond gap)
        val nearA = Offset(
            xCenter.x * 0.45f + aCenter.x * 0.55f,
            xCenter.y * 0.45f + aCenter.y * 0.55f,
        )
        assertEquals(PadBtn.A, hitFaceCluster(nearA, rects, current = null))

        // Far outside the diamond should return null
        assertNull(hitFaceCluster(Offset(10f, 10f), rects, current = null))
    }

    @Test
    fun hysteresisPreventsBoundaryChatterAndSwitchesWhenCloser() {
        val rects = sampleFaceRects()
        val aCenter = rects.getValue(PadBtn.A).center
        val xCenter = rects.getValue(PadBtn.X).center

        // Slightly closer to X than A (48% from X, 52% from A -> dX/dA ≈ 0.92 > 0.85):
        // should stay locked on A because of 15% hysteresis.
        val slightCross = Offset(
            xCenter.x * 0.52f + aCenter.x * 0.48f,
            xCenter.y * 0.52f + aCenter.y * 0.48f,
        )
        assertEquals(PadBtn.A, hitFaceCluster(slightCross, rects, current = PadBtn.A))

        // Clearly closer to X (35% from X, 65% from A -> dX/dA ≈ 0.54 < 0.85):
        // should switch to X.
        val clearCross = Offset(
            xCenter.x * 0.65f + aCenter.x * 0.35f,
            xCenter.y * 0.65f + aCenter.y * 0.35f,
        )
        assertEquals(PadBtn.X, hitFaceCluster(clearCross, rects, current = PadBtn.A))
    }

    @Test
    fun followStickOriginPullsBehindThumbAndClampsToBounds() {
        val radius = 100f
        val origin = Offset(200f, 500f)

        // Inside radius: origin stays fixed
        val inside = followStickOrigin(origin, Offset(250f, 500f), radius, 50f, 900f, 200f, 900f)
        assertEquals(origin, inside)

        // Past radius to the right: origin pulls right so dist(pos, newOrigin) == radius
        val pos = Offset(450f, 500f)
        val pulled = followStickOrigin(origin, pos, radius, 50f, 900f, 200f, 900f)
        assertEquals(350f, pulled.x, 0.01f)
        assertEquals(500f, pulled.y, 0.01f)
        assert(abs(hypot(pos.x - pulled.x, pos.y - pulled.y) - radius) < 0.01f)

        // Dragging past maxX clamps origin at maxX
        val clamped = followStickOrigin(origin, Offset(1200f, 500f), radius, 50f, 900f, 200f, 900f)
        assertEquals(900f, clamped.x, 0.01f)
    }

    @Test
    fun axialDeadzoneSnapsNearCardinalsAndPreservesDiagonals() {
        // Near-vertical up-slash with minor X bleed -> X snapped to 0
        assertEquals(Offset(0f, -0.8f), applyAxialDeadzone(Offset(0.18f, -0.8f)))
        // Near-horizontal with minor Y bleed -> Y snapped to 0
        assertEquals(Offset(0.9f, 0f), applyAxialDeadzone(Offset(0.9f, 0.2f)))
        // True diagonal preserved
        val diag = Offset(0.7f, -0.7f)
        assertEquals(diag, applyAxialDeadzone(diag))
    }
}
