package com.lattice.app

import android.content.Context
import android.content.SharedPreferences

/**
 * The one place the SharedPreferences file and its keys are named. Every
 * reader (activity, services, the boot receiver) goes through here so the
 * file name cannot drift between call sites again — it was a string literal
 * in four files before the Lattice rename.
 *
 * The PSK lives here too and is excluded from cloud backup / device transfer
 * by res/xml/data_extraction_rules.xml + backup_rules.xml: a restored backup
 * on a new phone must re-pair by QR rather than inherit the key.
 */
object Prefs {
    const val FILE = "lattice_prefs"

    const val KEY_HOST = "host"
    const val KEY_LAN_HOSTS = "lan_hosts"
    const val KEY_PSK = "pairing_psk"
    /** The music desk (MusicDesk): a second desk that gets only the phone's music. */
    const val KEY_MUSIC_HOST = "music_host"
    const val KEY_MUSIC_LAN = "music_lan_hosts"
    const val KEY_MUSIC_PSK = "music_psk"
    /** The desk's device pairing (DevicePairing, a v=2 link): pinned host kid, our kid, keystore alias, pending one-time code. */
    const val KEY_DEV_HK = "device_hk"
    const val KEY_DEV_KID = "device_kid"
    const val KEY_DEV_ALIAS = "device_alias"
    const val KEY_DEV_OTC = "device_otc"
    const val KEY_SLOT = "slot_index"
    const val KEY_PARTY_MODE = "party_mode"
    /** Terminal text size as a multiple of the width fit (0.5..4); 1 = fit. */
    const val KEY_TERM_ZOOM = "term_zoom"
    /** DesktopAuth.Enrol name: where the desktop-auth key stands with the desktop. */
    const val KEY_AUTH_STATE = "desktop_auth_state"

    /** Conversation mode: hands-free (tap to start / end) instead of hold-to-talk. Off by default. */
    const val KEY_CONV_HANDS_FREE = "conv_hands_free"

    /** The session dial: the edge it was used on last ("right" / "left"). */
    const val KEY_DIAL_EDGE = "dial_edge"
    /** The dial's touch band height in dp (120..200; Android exempts at most 200 dp per edge). */
    const val KEY_DIAL_BAND_DP = "dial_band_dp"
    const val DEFAULT_DIAL_BAND_DP = 200
    /** The band's centre as a percentage of the screen height (30..70). */
    const val KEY_DIAL_POSITION = "dial_position"
    const val DEFAULT_DIAL_POSITION = 50
    /** The page on screen when the app last went away: "desk", "list" or "s:<b>/<s>". */
    const val KEY_LAST_PAGE = "last_page"
    /** Prompt drafts, one key per session: this prefix + "<b>/<s>". */
    const val DRAFT_PREFIX = "draft:"

    fun of(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
