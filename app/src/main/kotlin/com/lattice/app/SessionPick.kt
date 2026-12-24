package com.lattice.app

/**
 * Which of the phone's media sessions the desk shows and commands.
 *
 * Android's own order says little about what the user was listening to: a
 * podcast player keeps its paused session alive for hours, often first in the
 * list, and hid the paused music behind it (2026-12-23). So the app that
 * played last stands, until another one plays.
 */
object SessionPick {
    data class Candidate(val app: String, val playing: Boolean, val speech: Boolean)

    /**
     * Index into [all] (Android's order), or -1 for none: the one playing,
     * else the one that played last ([lastPlayed], a package name), else the
     * first that does not say it is speech, else the first.
     */
    fun pick(all: List<Candidate>, lastPlayed: String?): Int {
        val rules = listOf<(Candidate) -> Boolean>(
            { it.playing },
            { lastPlayed != null && it.app == lastPlayed },
            { !it.speech },
            { true },
        )
        return rules.firstNotNullOfOrNull { r -> all.indexOfFirst(r).takeIf { it >= 0 } } ?: -1
    }
}
