package com.lattice.app

import com.lattice.app.PictureMath.Size
import com.lattice.app.PictureMath.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureMathTest {
    private val box = Size(1000f, 2000f)

    @Test fun fitShowsAllAndCoverFills() {
        assertEquals(Size(1000f, 500f), PictureMath.fit(Size(2000f, 1000f), box))
        assertEquals(Size(4000f, 2000f), PictureMath.cover(Size(2000f, 1000f), box))
    }

    @Test fun thePointUnderTheFingersStays() {
        val base = Size(1000f, 2000f)
        val v = PictureMath.zoom(View(), 2f, 200f, -300f, 0f, 0f, base, box)
        // A point p of the picture is drawn at p*scale + offset: (200,-300) still is where it was.
        assertEquals(200f, 200f * v.scale + v.x, 0.01f); assertEquals(-300f, -300f * v.scale + v.y, 0.01f)
    }

    @Test fun neverPastItsEdgeNorSmallerThanWhole() {
        val base = Size(1000f, 500f)
        assertEquals(View(1f, 0f, 0f), PictureMath.zoom(View(), 0.2f, 50f, 50f, 500f, 500f, base, box))
        val v = PictureMath.clamp(View(2f, 9999f, 9999f), base, box)
        assertEquals(500f, v.x, 0f); assertEquals(0f, v.y, 0f)   // still shorter than the box: centred
        assertEquals(PictureMath.MAX, PictureMath.clamp(View(99f), base, box).scale, 0f)
    }

    @Test fun aDragAtTheEdgeIsThePagers() {
        val base = Size(1000f, 500f)
        assertFalse(PictureMath.canPan(View(), -20f, base, box))
        assertTrue(PictureMath.canPan(View(2f, 0f, 0f), -20f, base, box))
        assertFalse(PictureMath.canPan(View(2f, -500f, 0f), -20f, base, box))
        assertTrue(PictureMath.canPan(View(2f, -500f, 0f), 20f, base, box))
    }

    @Test fun doubleTapInAndOut() {
        val base = Size(1000f, 2000f)
        val v = PictureMath.doubleTap(View(), 0f, 0f, base, box)
        assertEquals(2f, v.scale, 0f); assertEquals(View(), PictureMath.doubleTap(v, 0f, 0f, base, box))
    }

    @Test fun theCropIsWhatTheScreenShows() {
        val pic = Size(2000f, 1000f); val base = PictureMath.cover(pic, box)
        assertEquals(PictureMath.Crop(750, 0, 1250, 1000), PictureMath.crop(View(), pic, base, box))
        // Moved fully right: its left edge.
        assertEquals(PictureMath.Crop(0, 0, 500, 1000), PictureMath.crop(PictureMath.clamp(View(1f, 9999f, 0f), base, box), pic, base, box))
        assertEquals(PictureMath.Crop(875, 250, 1125, 750), PictureMath.crop(View(2f), pic, base, box))
    }

    @Test fun onlyHugePicturesShrink() {
        assertEquals(1f, PictureMath.decodeScale(3840, 2160), 0f)
        assertTrue(PictureMath.decodeScale(8000, 6000) < 0.6f)
        assertEquals(8192f / 20000, PictureMath.decodeScale(400, 20000), 0.001f)
    }
}
