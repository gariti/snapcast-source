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
    const val KEY_SLOT = "slot_index"
    const val KEY_PARTY_MODE = "party_mode"
    /** Mirror capture rate in frames per second (1..15); 4 is the default. */
    const val KEY_MIRROR_FPS = "mirror_fps"
    const val DEFAULT_MIRROR_FPS = 4
    /** Seconds without a touch before the mirror pauses; 0 = never. */
    const val KEY_MIRROR_IDLE_S = "mirror_idle_s"
    const val DEFAULT_MIRROR_IDLE_S = 60
    /** Keep mirroring on a metered (mobile data) network. */
    const val KEY_MIRROR_ON_METERED = "mirror_on_metered"
    /** Terminal text size as a multiple of the width fit (0.5..4); 1 = fit. */
    const val KEY_TERM_ZOOM = "term_zoom"
    /** DesktopAuth.Enrol name: where the desktop-auth key stands with the desktop. */
    const val KEY_AUTH_STATE = "desktop_auth_state"

    /** Conversation mode: hands-free (tap to start / end) instead of hold-to-talk. Off by default. */
    const val KEY_CONV_HANDS_FREE = "conv_hands_free"

    fun of(context: Context): SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
