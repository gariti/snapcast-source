package com.lattice.app

import com.lattice.app.lx.ThemeSpec
import kotlin.math.abs
import kotlin.math.pow

/**
 * How the rolled-out dial reads (frame B2), as plain numbers so the JVM tests
 * can check the contrast with the default theme. Colours are ARGB ints.
 *
 * The dial sits on a solid backing ([BACKING_ALPHA] of `ground`) over a
 * scrim on the rest of the page ([SCRIM_ALPHA] of `ground`). Every detent
 * within [LABEL_SPAN] of the pointer is named beside its dot, its alpha
 * falling off with the distance; the current one gets the large title and
 * "state · n of N".
 */
object DialLook {
    const val BACKING_ALPHA = 0.94f
    const val SCRIM_ALPHA = 0.55f
    /** Detents named either side of the pointer. */
    const val LABEL_SPAN = 3
    /** The screen margin no label crosses, dp. */
    const val MARGIN_DP = 16f
    /** From a dot's centre to the near end of its label, dp. */
    const val GAP_DP = 18f
    /** How far past the rim the backing reaches, dp: it holds the labels. */
    const val BACKING_REACH_DP = 150f

    /** The alpha of a neighbour's label [d] detents from the pointer (the mockup's falloff); 0 = not named. */
    fun labelAlpha(d: Int): Float = when (abs(d)) {
        0 -> 1f
        1 -> 0.86f
        2 -> 0.72f
        3 -> 0.58f
        else -> 0f
    }

    /** The detents named around [cur] on a dial of [n], nearest first after the current one. */
    fun labelled(cur: Int, n: Int): List<Int> =
        (0..LABEL_SPAN).flatMap { d -> if (d == 0) listOf(cur) else listOf(cur - d, cur + d) }.filter { it in 0 until n }

    /** The theme role a page's state is drawn in, or null for the plain ink. */
    fun stateRole(state: String): String? = when (state) {
        "needs-you" -> "caution"
        "writing", "starting" -> "accent"
        "ready" -> "ok"
        else -> null
    }

    /** A neighbour's label colour: its state's role, else the full ink; times the falloff. */
    fun labelColor(spec: ThemeSpec, state: String, d: Int): Int =
        withAlpha(spec.color(stateRole(state) ?: "ink"), labelAlpha(d))

    /** The current label's title: the full ink. */
    fun titleColor(spec: ThemeSpec): Int = spec.color("ink")

    /** The current label's "state · n of N": the state's role, else the ink at the secondary level. */
    fun captionColor(spec: ThemeSpec, state: String): Int =
        stateRole(state)?.let { spec.color(it) } ?: withAlpha(spec.color("ink"), spec.ink2)

    /**
     * The worst ground a label can sit on: the backing over a page that is
     * pure white where it shows through (the scrim is not counted).
     */
    fun worstBacking(spec: ThemeSpec): Int = over(withAlpha(spec.color("ground"), BACKING_ALPHA), 0xFFFFFFFF.toInt())

    fun withAlpha(argb: Int, a: Float): Int {
        val base = ((argb ushr 24) and 0xFF) / 255f
        return (((base * a) * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or (argb and 0xFFFFFF)
    }

    /** [fg] composited over the opaque [bg]. */
    fun over(fg: Int, bg: Int): Int {
        val a = ((fg ushr 24) and 0xFF) / 255f
        fun ch(s: Int) = (((fg shr s) and 0xFF) * a + ((bg shr s) and 0xFF) * (1 - a) + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** WCAG relative luminance of an opaque colour. */
    fun luminance(argb: Int): Double {
        fun lin(s: Int): Double {
            val c = ((argb shr s) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(16) + 0.7152 * lin(8) + 0.0722 * lin(0)
    }

    /** WCAG contrast of [fg] (any alpha) drawn on the opaque [bg]. */
    fun contrast(fg: Int, bg: Int): Double {
        val a = luminance(over(fg, bg)); val b = luminance(bg)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }
}
