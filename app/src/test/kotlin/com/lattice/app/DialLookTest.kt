package com.lattice.app

import com.lattice.app.lx.ThemeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DialLookTest {
    private val spec = ThemeSpec.DEFAULT
    private val states = listOf("", "needs-you", "writing", "starting", "ready", "idle", "asleep")

    @Test fun backingIsSolidAndTheScrimDims() {
        assertTrue(DialLook.BACKING_ALPHA >= 0.92f)
        assertEquals(0.55f, DialLook.SCRIM_ALPHA, 0.001f)
    }

    @Test fun everyDetentWithinThreeIsNamed() {
        assertEquals(listOf(4, 3, 5, 2, 6, 1, 7), DialLook.labelled(4, 10))
        assertEquals(listOf(0, 1, 2, 3), DialLook.labelled(0, 5))
        assertEquals(listOf(1, 0, 2), DialLook.labelled(1, 3))
        for (d in -3..3) assertTrue(DialLook.labelAlpha(d) > 0f)
        assertEquals(0f, DialLook.labelAlpha(4))
        // Falls off with distance.
        assertTrue(DialLook.labelAlpha(1) > DialLook.labelAlpha(2) && DialLook.labelAlpha(2) > DialLook.labelAlpha(3))
    }

    @Test fun theCurrentLabelReadsAtFourPointFive() {
        val bg = DialLook.worstBacking(spec)
        val title = DialLook.contrast(DialLook.titleColor(spec), bg)
        assertTrue("title $title", title >= 4.5)
        for (st in states) {
            val c = DialLook.contrast(DialLook.captionColor(spec, st), bg)
            assertTrue("caption '$st' $c", c >= 4.5)
        }
    }

    @Test fun neighbourLabelsReadAtThree() {
        val bg = DialLook.worstBacking(spec)
        for (st in states) for (d in 1..DialLook.LABEL_SPAN) {
            val c = DialLook.contrast(DialLook.labelColor(spec, st, d), bg)
            assertTrue("neighbour '$st' at $d: $c", c >= 3.0)
        }
    }

    @Test fun contrastMath() {
        assertEquals(21.0, DialLook.contrast(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.01)
        assertEquals(1.0, DialLook.contrast(0x00FFFFFF, 0xFF000000.toInt()), 0.01)
    }
}
