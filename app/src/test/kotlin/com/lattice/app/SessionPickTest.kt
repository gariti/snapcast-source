package com.lattice.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SessionPickTest {
    private fun s(app: String, playing: Boolean = false, speech: Boolean = false) =
        SessionPick.Candidate(app, playing, speech)

    @Test fun pausedMusicIsNotHiddenByAPodcastListedFirst() {
        assertEquals(1, SessionPick.pick(listOf(s("podcast"), s("tidal")), "tidal"))
    }

    @Test fun aPodcastThatPlayedLastStays() {
        assertEquals(1, SessionPick.pick(listOf(s("tidal"), s("podcast", speech = true)), "podcast"))
    }

    @Test fun whateverIsPlayingWins() {
        assertEquals(0, SessionPick.pick(listOf(s("podcast", playing = true, speech = true), s("tidal")), "tidal"))
    }

    @Test fun withNoHistoryMusicComesBeforeSpeech() {
        val all = listOf(s("podcast", speech = true), s("tidal"))
        assertEquals(1, SessionPick.pick(all, null))
        // The last player's session is gone: the same rule.
        assertEquals(1, SessionPick.pick(all, "spotify"))
    }

    @Test fun oneSessionOrNone() {
        assertEquals(0, SessionPick.pick(listOf(s("podcast", speech = true)), "tidal"))
        assertEquals(-1, SessionPick.pick(emptyList(), "tidal"))
    }
}
