package com.lattice.app

import com.lattice.app.DialMath.Release
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class DialMathTest {
    private val d = 2.625f // px per dp, a Pixel 7

    @Test fun inwardMirrorsTheLeftEdge() {
        assertEquals(10f, DialMath.inward(1070f, 1080f, rightEdge = true), 0f)
        assertEquals(10f, DialMath.inward(10f, 1080f, rightEdge = false), 0f)
    }

    @Test fun angleIsZeroOnThePointerLineAndPositiveBelow() {
        assertEquals(0.0, DialMath.angle(100f, 500f, 50f, 500f), 1e-9)
        assertTrue(DialMath.angle(100f, 600f, 50f, 500f) > 0)
        assertTrue(DialMath.angle(100f, 400f, 50f, 500f) < 0)
    }

    @Test fun deltaFoldsAcrossPi() {
        assertEquals(0.2, DialMath.delta(PI - 0.1, -PI + 0.1) * -1, 1e-9)
    }

    @Test fun movingDownAlongTheCurveRaisesTheDetent() {
        val stepArc = 200.0 * DialMath.STEP_RAD
        // Sweep exactly one step at the rim's radius.
        val r = DialMath.advance(2.0, 0.0, DialMath.STEP_RAD, 200.0, stepArc)
        assertEquals(3.0, r, 1e-9)
        // Same angle at half the radius is half the travel.
        assertEquals(2.5, DialMath.advance(2.0, 0.0, DialMath.STEP_RAD, 100.0, stepArc), 1e-9)
        assertEquals(1.0, DialMath.advance(2.0, 0.0, -DialMath.STEP_RAD, 200.0, stepArc), 1e-9)
    }

    @Test fun angleToDetentRoundsAndClamps() {
        assertEquals(2, DialMath.detent(2.49, 5))
        assertEquals(3, DialMath.detent(2.51, 5))
        assertEquals(0, DialMath.detent(-3.0, 5))      // no wrap below the Desk
        assertEquals(4, DialMath.detent(9.0, 5))       // no wrap past the last session
        assertEquals(4.0, DialMath.clamp(9.0, 5), 0.0) // and no overshoot drawn
        assertEquals(0, DialMath.detent(3.0, 1))
    }

    @Test fun detentsAboveThePointerAreDrawnAbove() {
        val (x0, y0) = DialMath.position(3, 3.0, 200.0)
        assertEquals(200.0, x0, 1e-9); assertEquals(0.0, y0, 1e-9)
        assertTrue(DialMath.position(4, 3.0, 200.0).second < 0)
        assertTrue(DialMath.position(2, 3.0, 200.0).second > 0)
        assertTrue(DialMath.visible(5, 3.0))
        assertFalse(DialMath.visible(8, 3.0))
    }

    @Test fun aSlowDragLandsOnTheDetentUnderThePointer() {
        val r = DialMath.release(1, 3.2, 6, 900, -10f, 160f * d, 120f * d, 140f * d, d, rightEdge = true)
        assertEquals(Release.Go(3), r)
    }

    @Test fun aQuickFlickIsOneDetent() {
        // Inward from the right edge: the next page.
        assertEquals(Release.Go(3), DialMath.release(2, 2.1, 6, 120, 60f * d, 4f * d, 60f * d, 60f * d, d, rightEdge = true))
        // Inward from the left edge: the previous page.
        assertEquals(Release.Go(1), DialMath.release(2, 2.1, 6, 120, 60f * d, 4f * d, 60f * d, 60f * d, d, rightEdge = false))
        // Mostly vertical: down is next, up is previous.
        assertEquals(Release.Go(3), DialMath.release(2, 2.3, 6, 150, 2f * d, 30f * d, 15f * d, 15f * d, d, rightEdge = false))
        assertEquals(Release.Go(1), DialMath.release(2, 1.7, 6, 150, 2f * d, -30f * d, 15f * d, 15f * d, d, rightEdge = true))
    }

    @Test fun aFlickStopsAtTheEnds() {
        assertEquals(Release.Go(5), DialMath.release(5, 5.0, 6, 100, 50f * d, 0f, 50f * d, 50f * d, d, rightEdge = true))
        assertEquals(Release.Go(0), DialMath.release(0, 0.0, 6, 100, 50f * d, 0f, 50f * d, 50f * d, d, rightEdge = false))
    }

    @Test fun aTapIsNotAFlick() {
        assertEquals(Release.Go(2), DialMath.release(2, 2.0, 6, 80, 1f, 1f, 10f * d, 10f * d, d, rightEdge = true))
    }

    @Test fun slidingBackOffTheEdgeCancels() {
        assertEquals(Release.Cancel, DialMath.release(2, 4.0, 6, 800, 2f * d, 100f * d, 3f * d, 90f * d, d, rightEdge = true))
        // Never having come in, a lift at the edge is not a cancel.
        assertEquals(Release.Go(2), DialMath.release(2, 2.0, 6, 800, 0f, 0f, 3f * d, 10f * d, d, rightEdge = true))
    }

    @Test fun topBandFling() {
        assertEquals(3, DialMath.fling(2, 6, -200f, 100f))
        assertEquals(1, DialMath.fling(2, 6, 200f, 100f))
        assertEquals(2, DialMath.fling(2, 6, 50f, 100f))
        assertEquals(5, DialMath.fling(5, 6, -200f, 100f))
        assertEquals(0, DialMath.fling(0, 6, 200f, 100f))
    }

    @Test fun theBandStaysOnScreenAndUnderItsCap() {
        assertEquals(400f to 600f, DialMath.band(1000f, 200f, 0.5f))
        assertEquals(0f to 200f, DialMath.band(1000f, 200f, 0.0f))
        assertEquals(800f to 1000f, DialMath.band(1000f, 200f, 1.0f))
        assertEquals(0f to 100f, DialMath.band(100f, 200f, 0.5f))
    }
}
