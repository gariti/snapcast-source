package com.lattice.app

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * The proto-3 handshake on the 4906 link: a device-paired desk (a `v=2` pair
 * link). Pure Kotlin (java.security only) so the JVM tests pin every byte.
 *
 * Instead of one machine-wide pairing code, each phone holds its OWN device
 * key (P-256, AndroidKeyStore; [DeviceKey]) bound on the desktop to the person
 * who minted the one-time code. The desktop is pinned by `hk`, the first 8
 * bytes of SHA-256 over its public key (SPKI DER), carried in the QR.
 *
 *   1. phone → {t:"hello", proto:3, device, app, caps, nonce(16), kid:DEVKID}
 *   2. desk  → {t:"hello", proto, caps, nonce(16), hpub:SPKI, hsig:DER}
 *              phone checks proto ≥ 3, kid(hpub) == hk, and hsig over [hostPayload]
 *   3. phone → {t:"auth", sig:DER over [devicePayload]} (+ pub, code while a
 *              one-time code is pending: the first link after scanning)
 *   4. desk  → {t:"ready", kid} | {t:"bye", err:"auth"|"code"|"unknown-device",
 *              bsig: DER over [byePayload] by the desk's pinned key}
 *
 * After `ready` the link is proto 2 exactly (proto 3 is a superset). Those
 * frames carry NO MAC yet, so the desk offers proto 3 only over the tailnet
 * (WireGuard) and refuses it on the LAN fallback with an unsigned `bye lan`.
 */
object DeviceProto {
    const val PROTO = 3L
    const val NONCE_LEN = 16
    /** A kid (host or device): 16 lowercase hex = the first 8 bytes of SHA-256(SPKI DER). */
    const val KID_LEN = 16
    /** The one-time code: 26 base32 characters (128 bits). */
    const val OTC_LEN = 26

    private val HOST_DOMAIN = "slink-host-v1".toByteArray(Charsets.US_ASCII) + 0.toByte()
    private val DEV_DOMAIN = "slink-dev-v1".toByteArray(Charsets.US_ASCII) + 0.toByte()
    private val BYE_DOMAIN = "slink-bye-v1".toByteArray(Charsets.US_ASCII) + 0.toByte()

    /** What the desk signs to refuse us: "slink-bye-v1" 0x00 ‖ client_nonce ‖ server_nonce ‖ ascii(err). */
    fun byePayload(clientNonce: ByteArray, serverNonce: ByteArray, err: String): ByteArray {
        require(clientNonce.size == NONCE_LEN && serverNonce.size == NONCE_LEN)
        return BYE_DOMAIN + clientNonce + serverNonce + err.toByteArray(Charsets.US_ASCII)
    }

    /** A refusal is the desk's only with bsig by [hpub] (already checked against hk). Fails closed. */
    fun verifyBye(hpub: ByteArray, bye: Map<String, Any?>, clientNonce: ByteArray, serverNonce: ByteArray): Boolean {
        val err = bye["err"] as? String ?: return false
        val bsig = bye["bsig"] as? ByteArray ?: return false
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(hpub))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(byePayload(clientNonce, serverNonce, err))
                verify(bsig)
            }
        }.getOrDefault(false)
    }

    /** The name of a public key: hex(SHA-256(spki)[0..8]). */
    fun kidOf(spkiDer: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(spkiDer).take(8).joinToString("") { "%02x".format(it) }

    fun validKid(s: String): Boolean = s.length == KID_LEN && s.all { it in '0'..'9' || it in 'a'..'f' }

    /** What the desk signs: "slink-host-v1" 0x00 ‖ client_nonce ‖ server_nonce. */
    fun hostPayload(clientNonce: ByteArray, serverNonce: ByteArray): ByteArray {
        require(clientNonce.size == NONCE_LEN && serverNonce.size == NONCE_LEN)
        return HOST_DOMAIN + clientNonce + serverNonce
    }

    /** What the phone signs: "slink-dev-v1" 0x00 ‖ server_nonce ‖ client_nonce ‖ ascii(hk). */
    fun devicePayload(serverNonce: ByteArray, clientNonce: ByteArray, hk: String): ByteArray {
        require(clientNonce.size == NONCE_LEN && serverNonce.size == NONCE_LEN && validKid(hk))
        return DEV_DOMAIN + serverNonce + clientNonce + hk.toByteArray(Charsets.US_ASCII)
    }

    /** The phone's hello: proto 3 and its device kid. */
    fun hello(device: String, app: String, caps: List<String>, nonce: ByteArray, kid: String): Map<String, Any?> = mapOf(
        "t" to "hello", "proto" to PROTO, "device" to device, "app" to app,
        "caps" to caps, "nonce" to nonce, "kid" to kid,
    )

    /**
     * The phone's auth frame. [pub] and [code] go together, and only on the
     * first link after scanning (a one-time code still pending), and only
     * after the host proof verified: the code is never in the hello.
     */
    fun auth(sig: ByteArray, pub: ByteArray? = null, code: String? = null): Map<String, Any?> =
        if (pub != null && !code.isNullOrEmpty()) mapOf("t" to "auth", "sig" to sig, "pub" to pub, "code" to code)
        else mapOf("t" to "auth", "sig" to sig)

    sealed interface HostCheck {
        /** The desk proved it holds the pinned key. */
        data class Ok(val proto: Long, val serverNonce: ByteArray) : HostCheck
        /** Never trust this host: [why] is for the log. */
        data class Refused(val why: String) : HostCheck
    }

    /**
     * The desk's hello against the pinned [hk] and our [clientNonce]. Anything
     * but a proto-3 hello whose key hashes to [hk] and whose signature verifies
     * is [HostCheck.Refused].
     */
    fun checkHostHello(hello: Map<String, Any?>, hk: String, clientNonce: ByteArray): HostCheck {
        if (hello["t"] != "hello") return HostCheck.Refused("expected hello, got ${hello["t"]}")
        val proto = hello["proto"] as? Long ?: 0L
        if (proto < PROTO) return HostCheck.Refused("desk speaks proto $proto, device pairing needs $PROTO")
        val serverNonce = hello["nonce"] as? ByteArray ?: return HostCheck.Refused("hello missing nonce")
        if (serverNonce.size != NONCE_LEN) return HostCheck.Refused("bad nonce length ${serverNonce.size}")
        val hpub = hello["hpub"] as? ByteArray ?: return HostCheck.Refused("hello missing hpub")
        val hsig = hello["hsig"] as? ByteArray ?: return HostCheck.Refused("hello missing hsig")
        if (!verifyHost(hpub, hsig, hk, clientNonce, serverNonce)) return HostCheck.Refused("desk failed host proof")
        return HostCheck.Ok(minOf(proto, PROTO), serverNonce)
    }

    /** kid(hpub) == hk AND hsig is SHA256withECDSA by hpub over [hostPayload]. Fails closed. */
    fun verifyHost(hpub: ByteArray, hsig: ByteArray, hk: String, clientNonce: ByteArray, serverNonce: ByteArray): Boolean {
        if (!validKid(hk)) return false
        if (!MessageDigest.isEqual(kidOf(hpub).toByteArray(), hk.toByteArray())) return false
        return runCatching {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(hpub))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(hostPayload(clientNonce, serverNonce))
                verify(hsig)
            }
        }.getOrDefault(false)
    }

    /**
     * The desk refused this phone with a `bye` SIGNED by the pinned host key
     * over this handshake's nonces. Only this kind of refusal may change the
     * stored pairing (drop the code, back off as forgotten). An unsigned bye
     * proves nothing: the frames after the host proof are not MACed, so a
     * man in the middle can relay a genuine proof and then inject one.
     */
    class DeskRefused(val refusal: Refusal, msg: String) : Exception(msg)

    /**
     * A handshake that completed: what the session needs. [serverNonce] is the
     * desk's hello nonce, the link nonce `authe`'s proof binds to ([EnrolProof]).
     */
    class Linked(val proto: Long, val caps: Set<String>, val usedCode: Boolean, val serverNonce: ByteArray)

    /**
     * The whole proto-3 handshake over [send] / [recv] (one frame each), for
     * the desk at [host]. Pure apart from [dev], so the JVM tests drive it
     * against a fake desk.
     *
     * A `bye` is the desk's word only when it carries `bsig`, a signature by
     * the pinned host key over [byePayload] with THIS handshake's nonces.
     * Anything else — a bye in place of the hello, an unsigned or badly
     * signed bye after it — is an ordinary connection failure with NO side
     * effects: no [ControlChannelClient.DeviceCredential.onRefused], no
     * dropped code, no forgotten-device backoff; the caller moves on to its
     * next address. Otherwise anyone on the path (the plaintext LAN fallback
     * included, even after relaying a genuine host proof) could un-pair this
     * phone with one forged frame (2026-12-15 security review).
     */
    fun handshake(
        dev: ControlChannelClient.DeviceCredential,
        host: String,
        clientNonce: ByteArray,
        device: String,
        app: String,
        caps: List<String>,
        send: (Map<String, Any?>) -> Unit,
        recv: () -> Map<String, Any?>,
    ): Linked {
        send(hello(device, app, caps, clientNonce, dev.kid))
        val deskHello = recv()
        val ok = when (val c = checkHostHello(deskHello, dev.hk, clientNonce)) {
            is HostCheck.Refused -> throw Exception("${c.why} — refusing link")
            is HostCheck.Ok -> c
        }
        val code = dev.pendingCode()
        val sig = dev.sign(devicePayload(ok.serverNonce, clientNonce, dev.hk))
        send(auth(sig, code?.let { dev.publicKey() }, code))
        val ready = recv()
        if (ready["t"] == "bye") {
            val hpub = deskHello["hpub"] as ByteArray  // checkHostHello verified it against hk
            if (!verifyBye(hpub, ready, clientNonce, ok.serverNonce)) {
                throw Exception("unsigned or forged bye (${ready["err"]}) — ignored, link failed")
            }
            val r = Refusal.of(ready["err"])
            dev.onRefused(r, host)
            throw DeskRefused(r, "desk said bye (${ready["err"]})")
        }
        if (ready["t"] != "ready") throw Exception("auth rejected (${ready["t"]}/${ready["err"]})")
        val kid = ready["kid"] as? String
        if (kid != null && kid != dev.kid) throw Exception("desk named another device ($kid) — refusing link")
        dev.onReady(host, usedCode = code != null)
        @Suppress("UNCHECKED_CAST")
        val deskCaps = (deskHello["caps"] as? List<Any?>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
        return Linked(ok.proto, deskCaps, code != null, ok.serverNonce)
    }

    /** How the desk ended a proto-3 handshake. */
    enum class Refusal(val wire: String) {
        Auth("auth"), Code("code"), UnknownDevice("unknown-device"), Proto("proto"), Other("");

        companion object {
            fun of(err: Any?): Refusal = entries.firstOrNull { it != Other && it.wire == err } ?: Other
        }
    }
}
