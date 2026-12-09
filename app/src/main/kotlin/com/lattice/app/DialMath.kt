package com.lattice.app

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The session dial's geometry, with no Android in it (unit-tested in
 * `DialMathTest`). Pixels in, detents out.
 *
 * The dial is a wheel whose hub sits just off one screen edge. Detent `i`
 * (0 = Desk, 1 = the session list, then one per awake session) is drawn on the
 * rim at an angle from the POINTER line, the horizontal through the hub: the
 * detent the dial has turned to sits on that line, higher detents above it,
 * lower ones below. Turning is measured as the thumb's travel ALONG the curve
 * (the angle it sweeps round the hub × its distance from the hub), so a thumb
 * near the edge and one out on the rim turn it the same per centimetre.
 *
 * Every function takes coordinates already MIRRORED for the edge: `x` is the
 * distance in from the dial's own edge, `y` is the screen's y. [inward] does
 * that for a raw x.
 */
object DialMath {
    /** Degrees between two detents on the rim. */
    const val STEP_DEG = 22.0
    val STEP_RAD = STEP_DEG * PI / 180.0

    /** A lift this soon after the touch-down is a flick. */
    const val FLICK_MS = 250L

    /** Distance from the edge (dp) inside which a lift cancels: the thumb slid back off the edge. */
    const val CANCEL_DP = 6f

    /** How far in (dp) the thumb has to come for a later return to the edge to count as "slid back". */
    const val ARM_DP = 20f

    /** [rawX] on a screen [width] wide → distance in from the dial's edge. */
    fun inward(rawX: Float, width: Float, rightEdge: Boolean): Float = if (rightEdge) width - rawX else rawX

    /**
     * The pointer's angle round the hub, in radians, in the dial's own frame:
     * 0 on the pointer line, positive BELOW it (screen y grows down). The hub
     * is [hubOut] beyond the edge, at height [hubY].
     */
    fun angle(x: Float, y: Float, hubOut: Float, hubY: Float): Double =
        atan2((y - hubY).toDouble(), (x + hubOut).toDouble())

    /** (a − b) folded into (−π, π]. */
    fun delta(a: Double, b: Double): Double {
        var d = a - b
        while (d > PI) d -= 2 * PI
        while (d <= -PI) d += 2 * PI
        return d
    }

    /**
     * Turn the dial by one pointer move. Moving DOWN along the curve brings the
     * detents above the pointer down to it, so the detent number rises. The
     * travel is the swept angle × the thumb's distance from the hub, in units
     * of [stepArc] (the rim distance between two detents).
     */
    fun advance(r: Double, prevAngle: Double, newAngle: Double, distFromHub: Double, stepArc: Double): Double =
        r + delta(newAngle, prevAngle) * distFromHub / stepArc

    /** The turn clamped to the detents that exist: no wrap, no bounce. */
    fun clamp(r: Double, n: Int): Double = if (n <= 1) 0.0 else r.coerceIn(0.0, (n - 1).toDouble())

    /** The detent under the pointer. */
    fun detent(r: Double, n: Int): Int = clamp(r, n).roundToInt()

    /**
     * Where detent [i] is drawn when the dial is turned to [r]: its offset from
     * the hub in the dial's frame (x inward from the hub, y down), for a rim of
     * [radius]. Detents above the pointer (i > r) are drawn above.
     */
    fun position(i: Int, r: Double, radius: Double): Pair<Double, Double> {
        val a = -(i - r) * STEP_RAD
        return radius * cos(a) to radius * sin(a)
    }

    /** True when detent [i] is close enough to the pointer line to be drawn (a half turn each way is plenty). */
    fun visible(i: Int, r: Double): Boolean = abs(i - r) * STEP_DEG < 80.0

    sealed class Release {
        data class Go(val detent: Int) : Release()
        data object Cancel : Release()
    }

    /**
     * What a lift means. [start] is the detent the dial opened on, [r] where it
     * was turned to, [n] the number of detents. [inwardNow] is the lift's
     * distance in from the edge (px) and [maxInward] the farthest in the thumb
     * came; [dx] (inward positive) and [dy] the total travel; [density] px per dp.
     *
     * - Slid back off the edge (came in past [ARM_DP], lifted within [CANCEL_DP]
     *   of it) → Cancel.
     * - A flick (lifted within [FLICK_MS], travel under one detent) → ONE
     *   detent: inward = the next page from the right edge and the previous
     *   from the left, unless the flick was mostly vertical (down = next).
     * - Otherwise → the detent under the pointer; the same one as [start] is
     *   still a Go (nothing changes).
     */
    fun release(
        start: Int, r: Double, n: Int, durationMs: Long,
        dx: Float, dy: Float, inwardNow: Float, maxInward: Float, density: Float, rightEdge: Boolean,
    ): Release {
        if (maxInward > ARM_DP * density && inwardNow <= CANCEL_DP * density) return Release.Cancel
        val turned = detent(r, n)
        val moved = abs(dx) + abs(dy)
        if (durationMs <= FLICK_MS && turned == detent(start.toDouble(), n) && moved > 12f * density) {
            val dir = if (abs(dy) > abs(dx)) (if (dy > 0) 1 else -1) else (if (rightEdge) 1 else -1)
            return Release.Go((start + dir).coerceIn(0, maxOf(0, n - 1)))
        }
        return Release.Go(turned)
    }

    /** A horizontal fling on the top band: a swipe toward the left turns to the next page. */
    fun fling(current: Int, n: Int, dx: Float, threshold: Float): Int = when {
        dx <= -threshold -> (current + 1).coerceAtMost(n - 1)
        dx >= threshold -> (current - 1).coerceAtLeast(0)
        else -> current
    }

    /**
     * The touch-down band, in px: [heightPx] tall (Android exempts at most
     * 200 dp per edge from its back gesture), centred at [position] (0..1) of
     * the screen height and kept on screen.
     */
    fun band(screenH: Float, heightPx: Float, position: Float): Pair<Float, Float> {
        val h = heightPx.coerceAtMost(screenH)
        val top = (screenH * position - h / 2f).coerceIn(0f, screenH - h)
        return top to top + h
    }
}
