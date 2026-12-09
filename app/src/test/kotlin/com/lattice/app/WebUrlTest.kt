package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebUrlTest {
    @Test fun httpAndHttpsAreOpenable() {
        assertEquals("https://claude.ai/artifact/X?a=1#b", deskOpenable("https://claude.ai/artifact/X?a=1#b"))
        assertEquals("http://localhost:5174/", deskOpenable("http://localhost:5174/"))
        assertEquals("https://Example.com/", deskOpenable("HTTPS://Example.com/"))
    }

    @Test fun otherSchemesAreRefused() {
        for (u in listOf(
            "file:///etc/passwd", "javascript:alert(1)", "intent://x#Intent;end", "data:text/html,hi",
            "lattice://pair?code=1", "ftp://host/x", "mailto:a@b.c",
        )) assertNull(u, deskOpenable(u))
    }

    @Test fun malformedAddressesAreRefused() {
        assertNull(deskOpenable("-https://x.y/"))
        assertNull(deskOpenable("--help"))
        assertNull(deskOpenable("https://x.y/\nrm"))
        assertNull(deskOpenable("https://x.y/a b"))
        assertNull(deskOpenable("https://x.y/\u0000"))
        assertNull(deskOpenable("https:///path"))
        assertNull(deskOpenable("https:x.y"))
        assertNull(deskOpenable(""))
        assertNull(deskOpenable(null))
        assertNull(deskOpenable("https://x.y/" + "a".repeat(2048)))
    }
}
