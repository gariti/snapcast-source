package com.lattice.app

import android.service.quicksettings.TileService

/**
 * Quick Settings tiles are reachable from the LOCK SCREEN. A tile that sends
 * words to the desktop (Dictate types into the focused window, Converse
 * prompts an Agent Session that has tools) must not act for whoever picked
 * the phone up: the tap goes through the keyguard first (security review,
 * 2026-12-08), and a locked tile shows nothing a stranger could read.
 */
object TileGuard {
    /** Does a tap need the keyguard dismissed first? Pure, for the tests.
     *  `secure` alone counts: unlockAndRun runs at once when already unlocked. */
    fun needsUnlock(locked: Boolean, secure: Boolean): Boolean = locked || secure

    /** What a LOCKED Converse tile may show: the state's name, never its text
     *  (the transcript, an error naming a session). */
    fun redact(s: ConvProtocol.State): ConvProtocol.State = when (s) {
        is ConvProtocol.State.Thinking -> ConvProtocol.State.Thinking("")
        is ConvProtocol.State.Error -> ConvProtocol.State.Error("")
        else -> s
    }
}

/** Run [block] for a tile tap, behind the keyguard when the phone is locked. */
fun TileService.runUnlocked(block: () -> Unit) {
    if (TileGuard.needsUnlock(isLocked, isSecure)) unlockAndRun { block() } else block()
}
