package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VizBandsTest {
    private fun tone(hz: Double) = ByteArray(1024) { (128 + 120 * sin(2 * PI * hz * it / 48000)).toInt().toByte() }
    private fun IntArray.top() = indices.maxByOrNull { this[it] }!!

    @Test fun aToneStandsInItsOwnPlace() {
        val bass = VizBands(48000, 1024).of(tone(100.0), -12.0).bands.top()
        val mid = VizBands(48000, 1024).of(tone(1000.0), -12.0).bands.top()
        val high = VizBands(48000, 1024).of(tone(8000.0), -12.0).bands.top()
        // 45 log steps from 40 Hz to 16 kHz: 1 kHz is at 24, 8 kHz at 39.
        assertTrue("$bass $mid $high", bass < 12 && mid in 22..26 && high in 37..41)
    }

    @Test fun silenceIsFlat() {
        val f = VizBands(48000, 1024).of(ByteArray(1024) { 128.toByte() }, -96.0)
        assertEquals(0, f.level)
        assertEquals(45, f.bands.size)
    }

    @Test fun aQuietMomentIsLowerThanTheLoudOneBeforeIt() {
        // The capture is scaled to its own peak: the same bytes both times.
        val v = VizBands(48000, 1024)
        // Bass: untilted, so a full-scale tone does not run past the top.
        val loud = v.of(tone(100.0), -12.0).bands.max()
        val quiet = v.of(tone(100.0), -36.0).bands.max()
        assertTrue("$loud $quiet", loud > 90 && quiet in 20..75)
    }

    @Test fun aQuietSongIsNotFlat() {
        // Turned down, everything is quiet: next to itself it is loud.
        assertTrue(VizBands(48000, 1024).of(tone(1000.0), -45.0).bands.max() > 90)
    }
}
