package com.lattice.app

/**
 * Which links [MediaSessionBeaconService] may open, from what is stored.
 *
 * Notification access is a MEDIA permission. It decides the music desk's
 * media-only link and nothing else: the paired desk's link carries sessions,
 * desktop auth, dictation and agent notifications, none of which need it.
 * Gating the whole service on it told a second person without the grant that
 * their desk "is not answering" (2026-12-20).
 */
object LinkGate {
    /** The paired desk: an address, and a complete shared code or a device pairing. */
    fun desk(host: String, psk: String, devicePaired: Boolean): Boolean =
        host.isNotBlank() && (devicePaired || PairingCrypto.normalize(psk).length >= PairLinks.CODE_LEN)

    /** The music desk's link carries only what Notification access lets the phone read. */
    fun musicDesk(stored: Boolean, notificationAccess: Boolean): Boolean = stored && notificationAccess
}
