package com.lattice.app

import com.lattice.app.ConvProtocol.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TileGuardTest {
    @Test fun lockedOrSecureNeedsUnlock() {
        assertTrue(TileGuard.needsUnlock(locked = true, secure = true))
        assertTrue(TileGuard.needsUnlock(locked = true, secure = false))
        assertTrue(TileGuard.needsUnlock(locked = false, secure = true))
        assertFalse(TileGuard.needsUnlock(locked = false, secure = false))
    }

    @Test fun lockedTileShowsNoText() {
        assertEquals(State.Thinking(""), TileGuard.redact(State.Thinking("delete the prod database")))
        assertEquals(State.Error(""), TileGuard.redact(State.Error("no such session claude-secret-1")))
        assertEquals(State.Idle, TileGuard.redact(State.Idle))
        assertEquals(State.Listening, TileGuard.redact(State.Listening))
        assertEquals(State.Speaking, TileGuard.redact(State.Speaking))
    }
}
