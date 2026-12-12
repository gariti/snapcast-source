package com.lattice.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The music desk: a second desktop that shows this phone's music too.
 *
 * The app's link goes to ONE desk (the paired one) and carries everything:
 * remote, agent sessions, dictation, the fingerprint. A person with two desks
 * still wants the track on both (2026-12-12: the V3's Now Playing went blank
 * the day the Framework became the paired desk). So a pair link from another
 * desk can be ADDED instead of replacing the paired one; it is kept here,
 * with its own pairing code, and [MediaSessionBeaconService] opens a second
 * link to it that is media-only by construction:
 *
 *  - proto 1, so the desk's phone-link never relays session-class frames
 *    (remote, terminals, sessions) over it;
 *  - caps `media np cmd art seek` only, so the desk's fingerprint broker never
 *    sends it a challenge (phone-link gates `authq` on the `auth` cap) and the
 *    desk's media keys reach the phone's player and nothing else.
 *
 * The code lives in the same prefs file as the main one, so it is excluded
 * from backup and device transfer the same way (data_extraction_rules.xml).
 */
object MusicDesk {

    data class Desk(val host: String, val lan: List<String>, val code: String) {
        /** Every address it may answer on, tailnet name first. */
        val hosts: List<String> get() = (listOf(host) + lan).filter { it.isNotBlank() }.distinct()
    }

    /** The stored music desk, or null when there is none. */
    fun get(context: Context): Desk? {
        val p = Prefs.of(context)
        val host = p.getString(Prefs.KEY_MUSIC_HOST, "").orEmpty().trim()
        val code = PairingCrypto.normalize(p.getString(Prefs.KEY_MUSIC_PSK, "").orEmpty())
        if (host.isEmpty() || code.isEmpty()) return null
        val lan = p.getString(Prefs.KEY_MUSIC_LAN, "").orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotBlank() }
        return Desk(host, lan, code)
    }

    /** As [PairLinks.Stored], for [PairLinks.decide]. */
    fun stored(context: Context): PairLinks.Stored? =
        get(context)?.let { PairLinks.Stored(it.code, it.host, it.lan) }

    /** Keep [link]'s desk as the music desk (replaces any earlier one). */
    fun store(context: Context, link: PairLinks.Link) {
        Prefs.of(context).edit()
            .putString(Prefs.KEY_MUSIC_HOST, link.host)
            .putString(Prefs.KEY_MUSIC_LAN, link.lan.joinToString(","))
            .putString(Prefs.KEY_MUSIC_PSK, link.code)
            .apply()
        _desk.value = get(context)
    }

    fun forget(context: Context) {
        Prefs.of(context).edit()
            .remove(Prefs.KEY_MUSIC_HOST).remove(Prefs.KEY_MUSIC_LAN).remove(Prefs.KEY_MUSIC_PSK)
            .apply()
        _desk.value = null
    }

    private val _desk = MutableStateFlow<Desk?>(null)
    /** The stored desk, for the UI. Seeded by [load]. */
    val desk: StateFlow<Desk?> = _desk.asStateFlow()
    fun load(context: Context) { _desk.value = get(context) }

    private val _client = MutableStateFlow<ControlChannelClient?>(null)
    /** The live media-only link, set by the beacon service for its life. */
    val client: StateFlow<ControlChannelClient?> = _client.asStateFlow()
    fun publish(c: ControlChannelClient?) { _client.value = c }

    /** Caps of the media-only link. No `auth`, no session-class caps. */
    val CAPS = listOf("media", "np", "cmd", "art", "seek")
}
