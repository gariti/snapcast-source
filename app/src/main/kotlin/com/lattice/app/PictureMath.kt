package com.lattice.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where a picture sits on the screen, with no Android in it (unit-tested in
 * `PictureMathTest`). A picture is drawn centred at its base size times
 * [View.scale], moved by [View.x], [View.y] pixels. Full screen its base size
 * FITS the box; choosing a wallpaper, it COVERS it.
 */
object PictureMath {
    const val MAX = 8f
    const val DOUBLE = 2f

    data class Size(val w: Float, val h: Float)
    data class View(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)
    data class Crop(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun fit(pic: Size, box: Size): Size = scaled(pic, min(box.w / pic.w, box.h / pic.h))
    fun cover(pic: Size, box: Size): Size = scaled(pic, max(box.w / pic.w, box.h / pic.h))
    private fun scaled(s: Size, k: Float) = Size(s.w * k, s.h * k)

    /** How far it may move each way: until its edge meets the box's; not at all when it is narrower. */
    fun reach(base: Size, box: Size, scale: Float): Size =
        Size(max(0f, (base.w * scale - box.w) / 2), max(0f, (base.h * scale - box.h) / 2))

    fun clamp(v: View, base: Size, box: Size): View {
        val s = v.scale.coerceIn(1f, MAX)
        val r = reach(base, box, s)
        return View(s, v.x.coerceIn(-r.w, r.w), v.y.coerceIn(-r.h, r.h))
    }

    /** Zoom by [k] about ([cx], [cy]) (from the box's centre), then move; the point under the fingers stays there. */
    fun zoom(v: View, k: Float, cx: Float, cy: Float, dx: Float, dy: Float, base: Size, box: Size): View {
        val s = (v.scale * k).coerceIn(1f, MAX)
        val r = s / v.scale
        return clamp(View(s, cx + dx - (cx - v.x) * r, cy + dy - (cy - v.y) * r), base, box)
    }

    /** A double tap: in to [DOUBLE] about the finger, or back to the whole picture. */
    fun doubleTap(v: View, cx: Float, cy: Float, base: Size, box: Size): View =
        if (v.scale > 1.01f) View() else zoom(v, DOUBLE / v.scale, cx, cy, 0f, 0f, base, box)

    /** Whether a one-finger drag by [dx] still moves the picture; if not, it turns the page. */
    fun canPan(v: View, dx: Float, base: Size, box: Size): Boolean {
        val r = reach(base, box, v.scale).w
        return if (dx > 0) v.x < r - 0.5f else v.x > -r + 0.5f
    }

    /** The part of the picture (in its own pixels) the box shows. */
    fun crop(v: View, pic: Size, base: Size, box: Size): Crop {
        val k = base.w * v.scale / pic.w
        val left = (base.w * v.scale - box.w) / 2 - v.x
        val top = (base.h * v.scale - box.h) / 2 - v.y
        val l = (left / k).coerceIn(0f, pic.w - 1); val t = (top / k).coerceIn(0f, pic.h - 1)
        return Crop(
            l.roundToInt(), t.roundToInt(),
            min(pic.w, l + box.w / k).roundToInt().coerceAtLeast(l.roundToInt() + 1),
            min(pic.h, t + box.h / k).roundToInt().coerceAtLeast(t.roundToInt() + 1),
        )
    }

    /** What to shrink a [w] × [h] picture by so it can be decoded and drawn: ≤ 8192 a side, ≤ 12 million pixels. */
    fun decodeScale(w: Int, h: Int): Float {
        val px = w.toDouble() * h
        return min(1.0, min(8192.0 / max(w, h), Math.sqrt(12_000_000.0 / px))).toFloat()
    }
}
