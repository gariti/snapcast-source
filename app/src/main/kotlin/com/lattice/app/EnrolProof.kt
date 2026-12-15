package com.lattice.app

/**
 * Proof of possession for `authe` (desktop-auth enrolment). A public key is
 * not a secret, so offering one proves nothing: anyone linked as user B could
 * offer user A's key and have the desk bind it to B (2026-12-15 security
 * review). `authe` therefore carries `pop`, a DER SHA256withECDSA signature
 * by the NEW key over
 *
 *   "lattice-authe-v1" 0x00 || link_nonce[16] || ascii(kid)
 *
 * where link_nonce is the `nonce` the desk sent in its `hello` on THIS 4906
 * connection ([ControlChannelClient.linkNonce]). It changes every connection,
 * so a pop cannot be replayed onto another link: it is made on, and sent
 * over, the same one. Mirrors phone-link's check, byte for byte.
 *
 * Pure, so the JVM tests pin the bytes.
 */
object EnrolProof {
    const val NONCE_LEN = 16
    private val DOMAIN = "lattice-authe-v1".toByteArray(Charsets.US_ASCII) + byteArrayOf(0)
    private val KID = Regex("^[0-9a-f]{16}$")

    fun payload(linkNonce: ByteArray, kid: String): ByteArray {
        require(linkNonce.size == NONCE_LEN) { "link nonce must be $NONCE_LEN bytes, got ${linkNonce.size}" }
        require(KID.matches(kid)) { "kid must be 16 lowercase hex chars" }
        return DOMAIN + linkNonce + kid.toByteArray(Charsets.US_ASCII)
    }
}
