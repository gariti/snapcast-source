package com.lattice.app

import com.lattice.app.PairLinks.Decision
import com.lattice.app.PairLinks.Parsed
import com.lattice.app.PairLinks.Reason
import com.lattice.app.PairLinks.Stored
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** The v=2 pair link and the proto-3 handshake's bytes ([DeviceProto]). */
class DevicePairTest {

    // ---- v=2 links -----------------------------------------------------------

    private val otc = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"           // 26 base32 chars
    private val hk = "0123456789abcdef"
    private val none = Stored("", "nixos-1.tailb7f992.ts.net")
    private fun v2(q: String = "") = "lattice://pair?v=2&otc=$otc&hk=$hk&host=desk.tail.ts.net&lan=192.168.1.5$q"

    @Test fun aV2LinkParsesToADevicePairing() {
        val l = (PairLinks.parse(v2()) as Parsed.Ok).link
        assertTrue(l.devicePaired)
        assertEquals(otc, l.otc)
        assertEquals(hk, l.hk)
        assertEquals("", l.code)
        assertEquals("desk.tail.ts.net", l.host)
        assertEquals(listOf("192.168.1.5"), l.lan)
        assertEquals(listOf("desk.tail.ts.net", "192.168.1.5"), l.candidates)
    }

    @Test fun theOneTimeCodeIsNormalizedLikeAV1Code() {
        val raw = "abcd-efgh ijkl-mnop-qrst-uvwx-yz=="
        val l = (PairLinks.parse("lattice://pair?v=2&otc=${raw.replace(" ", "%20")}&hk=$hk&host=desk.tail.ts.net") as Parsed.Ok).link
        assertEquals(otc, l.otc)
    }

    @Test fun aFirstV2PairingAsks() {
        val d = PairLinks.decide(v2(), none) as Decision.ConfirmFirst
        assertTrue(d.link.devicePaired)
    }

    @Test fun aV2LinkWithoutItsCodeIsRefused() {
        assertEquals(Reason.MissingCode, refuse("lattice://pair?v=2&hk=$hk&host=desk.tail.ts.net"))
        // A v=1 code does not stand in for the one-time code.
        assertEquals(Reason.MissingCode, refuse("lattice://pair?v=2&code=ABCDEFGHIJKLMNOP&hk=$hk&host=desk.tail.ts.net"))
        assertEquals(Reason.BadCode, refuse("lattice://pair?v=2&otc=ABCDEFGHIJKLMNOP&hk=$hk&host=desk.tail.ts.net"))
        assertEquals(Reason.BadCode, refuse("lattice://pair?v=2&otc=${otc}AB&hk=$hk&host=desk.tail.ts.net"))
    }

    @Test fun aBadHostKeyIsRefused() {
        for (bad in listOf("", "0123456789abcde", "0123456789abcdef0", "0123456789abcdeg", "01234567-9abcdef")) {
            assertEquals(bad, Reason.BadHostKey, refuse("lattice://pair?v=2&otc=$otc&hk=$bad&host=desk.tail.ts.net"))
        }
        assertEquals(Reason.BadHostKey, refuse("lattice://pair?v=2&otc=$otc&host=desk.tail.ts.net"))
    }

    @Test fun aV2LinkKeepsTheV1HostRules() {
        assertEquals(Reason.NoHost, refuse("lattice://pair?v=2&otc=$otc&hk=$hk&lan=8.8.8.8"))
        assertEquals(Reason.BadHost, refuse("lattice://pair?v=2&otc=$otc&hk=$hk&host=desk%20x"))
    }

    @Test fun v1LinksAreUntouched() {
        val l = (PairLinks.parse("lattice://pair?v=1&code=ABCD-EFGH-IJKL-MNOP&host=desk.tail.ts.net") as Parsed.Ok).link
        assertFalse(l.devicePaired)
        assertEquals("ABCDEFGHIJKLMNOP", l.code)
        assertEquals("", l.otc)
        // hk on a v1 link means nothing.
        val l2 = (PairLinks.parse("lattice://pair?code=ABCDEFGHIJKLMNOP&hk=$hk&host=desk.tail.ts.net") as Parsed.Ok).link
        assertFalse(l2.devicePaired)
    }

    @Test fun aV2LinkOverAPskPairingAsksInRedAndNeverOffersAdd() {
        val psk = Stored("ABCDEFGHIJKLMNOP", "desk.tail.ts.net", listOf("192.168.1.5"))
        val same = PairLinks.decide(v2(), psk) as Decision.ConfirmReplace
        assertTrue(same.sameHost)
        assertTrue(same.codeChanges)
        assertFalse(same.canAdd)
        val other = PairLinks.decide(v2(), Stored("ABCDEFGHIJKLMNOP", "framework.tail.ts.net")) as Decision.ConfirmReplace
        assertFalse(other.canAdd)
    }

    @Test fun aV1LinkOverADevicePairingAsksToReplace() {
        val dev = Stored("", "desk.tail.ts.net", listOf("192.168.1.5"), hk = hk)
        val d = PairLinks.decide("lattice://pair?v=1&code=ABCDEFGHIJKLMNOP&host=desk.tail.ts.net&lan=192.168.1.5", dev)
        d as Decision.ConfirmReplace
        assertTrue(d.codeChanges)
        assertFalse(d.link.devicePaired)
    }

    @Test fun theSameV2QrWhileItsCodeIsPendingIsANoOp() {
        val dev = Stored("", "desk.tail.ts.net", listOf("192.168.1.5"), hk = hk, otc = otc)
        assertEquals(Decision.NoOp("desk.tail.ts.net"), PairLinks.decide(v2(), dev))
    }

    @Test fun aNewV2CodeForTheSameDeskIsAReplace() {
        // The desk forgot this phone, or the code was spent: a fresh code re-pairs.
        val dev = Stored("", "desk.tail.ts.net", listOf("192.168.1.5"), hk = hk, otc = "")
        val d = PairLinks.decide(v2(), dev) as Decision.ConfirmReplace
        assertTrue(d.sameHost)
        assertTrue(d.codeChanges)
        assertFalse(d.lanChanges)
    }

    @Test fun anotherDesksV2LinkIsAReplace() {
        val dev = Stored("", "desk.tail.ts.net", listOf("192.168.1.5"), hk = "fedcba9876543210")
        val d = PairLinks.decide(v2(), dev) as Decision.ConfirmReplace
        assertTrue(d.codeChanges)
    }

    private fun refuse(raw: String): Reason = (PairLinks.decide(raw, none) as Decision.Refuse).reason

    // ---- payload bytes -------------------------------------------------------

    private val cn = ByteArray(16) { 0x01 }
    private val sn = ByteArray(16) { 0x02 }

    private fun hex(s: String): ByteArray = s.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun hostPayloadBytes() {
        val expected = hex(
            "73 6c 69 6e 6b 2d 68 6f 73 74 2d 76 31" + // "slink-host-v1"
            "00" +
            "01".repeat(16) +                             // client nonce
            "02".repeat(16)                               // server nonce
        )
        assertArrayEquals(expected, DeviceProto.hostPayload(cn, sn))
        assertEquals(13 + 1 + 32, expected.size)
    }

    @Test fun devicePayloadBytes() {
        val expected = hex(
            "73 6c 69 6e 6b 2d 64 65 76 2d 76 31" +      // "slink-dev-v1"
            "00" +
            "02".repeat(16) +                             // server nonce first
            "01".repeat(16) +                             // then client nonce
            "30 31 32 33 34 35 36 37 38 39 61 62 63 64 65 66" // ascii("0123456789abcdef")
        )
        assertArrayEquals(expected, DeviceProto.devicePayload(sn, cn, "0123456789abcdef"))
        assertEquals(12 + 1 + 32 + 16, expected.size)
    }

    @Test fun theCodeRidesOnlyTheAuthFrameAndOnlyWithTheKey() {
        val hello = DeviceProto.hello("Pixel", "2.5.0", listOf("media"), cn, "aaaaaaaaaaaaaaaa")
        assertEquals(3L, hello["proto"])
        assertEquals("aaaaaaaaaaaaaaaa", hello["kid"])
        assertFalse("code" in hello || "otc" in hello)

        val first = DeviceProto.auth(byteArrayOf(1), byteArrayOf(2), otc)
        assertEquals(setOf("t", "sig", "pub", "code"), first.keys)
        assertEquals(otc, first["code"])
        val later = DeviceProto.auth(byteArrayOf(1))
        assertEquals(setOf("t", "sig"), later.keys)
    }

    // ---- host proof ----------------------------------------------------------

    private fun p256(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun signHost(kp: KeyPair, payload: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(payload); sign() }

    private fun kid(spki: ByteArray) = MessageDigest.getInstance("SHA-256").digest(spki).take(8).joinToString("") { "%02x".format(it) }

    private fun deskHello(kp: KeyPair, sig: ByteArray, proto: Long = 3L): Map<String, Any?> = mapOf(
        "t" to "hello", "proto" to proto, "caps" to listOf("media"), "nonce" to sn,
        "hpub" to kp.public.encoded, "hsig" to sig,
    )

    @Test fun kidIsTheFirstEightBytesOfTheSpkiHash() {
        val kp = p256()
        val k = DeviceProto.kidOf(kp.public.encoded)
        assertEquals(kid(kp.public.encoded), k)
        assertTrue(DeviceProto.validKid(k))
    }

    @Test fun aGenuineHostProofVerifies() {
        val kp = p256()
        val hk = kid(kp.public.encoded)
        val sig = signHost(kp, DeviceProto.hostPayload(cn, sn))
        assertTrue(DeviceProto.verifyHost(kp.public.encoded, sig, hk, cn, sn))
        val c = DeviceProto.checkHostHello(deskHello(kp, sig), hk, cn) as DeviceProto.HostCheck.Ok
        assertEquals(3L, c.proto)
        assertArrayEquals(sn, c.serverNonce)
        // A newer desk is talked to at 3.
        assertEquals(3L, (DeviceProto.checkHostHello(deskHello(kp, sig, proto = 4L), hk, cn) as DeviceProto.HostCheck.Ok).proto)
    }

    @Test fun anotherKeyIsRefusedEvenWithAValidSignature() {
        val pinned = p256()
        val imposter = p256()
        val hk = kid(pinned.public.encoded)
        val sig = signHost(imposter, DeviceProto.hostPayload(cn, sn))
        assertFalse(DeviceProto.verifyHost(imposter.public.encoded, sig, hk, cn, sn))
        assertTrue(DeviceProto.checkHostHello(deskHello(imposter, sig), hk, cn) is DeviceProto.HostCheck.Refused)
    }

    @Test fun aWrongHkIsRefused() {
        val kp = p256()
        val sig = signHost(kp, DeviceProto.hostPayload(cn, sn))
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, sig, "0123456789abcdef", cn, sn))
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, sig, "not-a-kid", cn, sn))
    }

    @Test fun aTamperedSignatureIsRefused() {
        val kp = p256()
        val hk = kid(kp.public.encoded)
        val sig = signHost(kp, DeviceProto.hostPayload(cn, sn))
        val bad = sig.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x01).toByte() }
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, bad, hk, cn, sn))
        // Garbage, an empty signature, and a signature over other nonces.
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, byteArrayOf(1, 2, 3), hk, cn, sn))
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, ByteArray(0), hk, cn, sn))
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, signHost(kp, DeviceProto.hostPayload(sn, cn)), hk, cn, sn))
        // The device payload signed by the host is not a host proof (domain separation).
        assertFalse(DeviceProto.verifyHost(kp.public.encoded, signHost(kp, DeviceProto.devicePayload(sn, cn, hk)), hk, cn, sn))
    }

    @Test fun anOldDeskOrAMissingProofIsRefused() {
        val kp = p256()
        val hk = kid(kp.public.encoded)
        val sig = signHost(kp, DeviceProto.hostPayload(cn, sn))
        // A proto-2 desk (PSK proof, no hpub) is never trusted for a device pairing.
        assertTrue(DeviceProto.checkHostHello(deskHello(kp, sig, proto = 2L), hk, cn) is DeviceProto.HostCheck.Refused)
        assertTrue(DeviceProto.checkHostHello(deskHello(kp, sig) - "hsig", hk, cn) is DeviceProto.HostCheck.Refused)
        assertTrue(DeviceProto.checkHostHello(deskHello(kp, sig) - "hpub", hk, cn) is DeviceProto.HostCheck.Refused)
        assertTrue(DeviceProto.checkHostHello(deskHello(kp, sig) - "nonce", hk, cn) is DeviceProto.HostCheck.Refused)
        assertTrue(DeviceProto.checkHostHello(deskHello(kp, sig) + ("t" to "bye"), hk, cn) is DeviceProto.HostCheck.Refused)
        // A non-key in hpub.
        assertTrue(DeviceProto.checkHostHello(deskHello(kp, sig) + ("hpub" to byteArrayOf(1, 2)), hk, cn) is DeviceProto.HostCheck.Refused)
    }

    @Test fun refusalsReadFromTheWire() {
        assertEquals(DeviceProto.Refusal.Code, DeviceProto.Refusal.of("code"))
        assertEquals(DeviceProto.Refusal.UnknownDevice, DeviceProto.Refusal.of("unknown-device"))
        assertEquals(DeviceProto.Refusal.Auth, DeviceProto.Refusal.of("auth"))
        assertEquals(DeviceProto.Refusal.Proto, DeviceProto.Refusal.of("proto"))
        assertEquals(DeviceProto.Refusal.Other, DeviceProto.Refusal.of("what"))
        assertEquals(DeviceProto.Refusal.Other, DeviceProto.Refusal.of(""))
        assertEquals(DeviceProto.Refusal.Other, DeviceProto.Refusal.of(null))
    }

    // ---- the handshake against a fake desk -----------------------------------

    /** A paired phone's credential, recording what the handshake did to it. */
    private class FakeCred(override val hk: String, var code: String? = "ABCDEFGHIJKLMNOPQRSTUVWXYZ") :
        ControlChannelClient.DeviceCredential {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        override val kid: String = DeviceProto.kidOf(key.public.encoded)
        val refused = mutableListOf<DeviceProto.Refusal>()
        var readyOn: String? = null
        override fun pendingCode(): String? = code
        override fun publicKey(): ByteArray = key.public.encoded
        override fun sign(payload: ByteArray): ByteArray =
            Signature.getInstance("SHA256withECDSA").run { initSign(key.private); update(payload); sign() }
        override fun onReady(host: String, usedCode: Boolean) { readyOn = host; if (usedCode) code = null }
        override fun onRefused(refusal: DeviceProto.Refusal, host: String) {
            refused += refusal
            // What the real one does: a refused code is dropped.
            if (refusal == DeviceProto.Refusal.Code) code = null
        }
    }

    /** Run the phone's handshake against a desk that answers with [frames], in order. */
    private fun run(dev: FakeCred, vararg frames: Map<String, Any?>): Result<DeviceProto.Linked> {
        val replies = ArrayDeque(frames.toList())
        val sent = mutableListOf<Map<String, Any?>>()
        return runCatching {
            DeviceProto.handshake(dev, "desk", cn, "Pixel", "2.5.0", listOf("media"),
                send = { sent += it }, recv = { replies.removeFirstOrNull() ?: throw java.io.EOFException("closed") })
        }.also { r -> if (r.isSuccess) assertTrue(sent.any { it["t"] == "auth" }) }
    }

    @Test fun aByeBeforeTheHostProofChangesNothing() {
        val desk = p256()
        for (err in listOf("unknown-device", "code", "auth", "proto")) {
            val dev = FakeCred(kid(desk.public.encoded))
            val r = run(dev, mapOf("t" to "bye", "err" to err))
            assertTrue("pre-auth bye ($err) is a failure", r.isFailure)
            assertFalse("pre-auth bye ($err) is not the desk's word", r.exceptionOrNull() is DeviceProto.DeskRefused)
            assertTrue("no onRefused for an unproven bye ($err)", dev.refused.isEmpty())
            assertEquals("the pairing code survives a pre-auth bye ($err)", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", dev.pendingCode())
        }
    }

    @Test fun anImposterSigningItsOwnHelloAndByeChangesNothing() {
        // An imposter can sign its own hello, but not with the pinned key.
        val pinned = p256()
        val imposter = p256()
        val dev = FakeCred(kid(pinned.public.encoded))
        val r = run(dev, deskHello(imposter, signHost(imposter, DeviceProto.hostPayload(cn, sn))),
            signedBye(imposter, "unknown-device"))
        assertFalse(r.exceptionOrNull() is DeviceProto.DeskRefused)
        assertTrue(dev.refused.isEmpty())
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ", dev.pendingCode())
    }

    private fun signedBye(kp: KeyPair, err: String, c: ByteArray = cn, s: ByteArray = sn): Map<String, Any?> =
        mapOf("t" to "bye", "err" to err, "bsig" to signHost(kp, DeviceProto.byePayload(c, s, err)))

    @Test fun byePayloadBytes() {
        val want = "slink-bye-v1".toByteArray() + byteArrayOf(0) + cn + sn + "code".toByteArray()
        assertArrayEquals(want, DeviceProto.byePayload(cn, sn, "code"))
    }

    @Test fun aRelayedProofThenAnInjectedByeChangesNothing() {
        // A MITM relays the genuine desk's hello (a real host proof) and then
        // answers the auth frame itself.
        val desk = p256()
        val mitm = p256()
        val hello = deskHello(desk, signHost(desk, DeviceProto.hostPayload(cn, sn)))
        val forged = listOf(
            mapOf("t" to "bye", "err" to "unknown-device"),                       // unsigned
            mapOf("t" to "bye", "err" to "code", "bsig" to byteArrayOf(1, 2, 3)),  // garbage
            signedBye(mitm, "unknown-device"),                                       // signed, wrong key
            signedBye(desk, "auth") + ("err" to "unknown-device"),                   // genuine sig, swapped err
            signedBye(desk, "code", c = ByteArray(16) { 9 }),                        // genuine sig, another handshake
        )
        for (bye in forged) {
            val dev = FakeCred(kid(desk.public.encoded))
            val r = run(dev, hello, bye)
            assertTrue(r.isFailure)
            assertFalse("forged bye believed: $bye", r.exceptionOrNull() is DeviceProto.DeskRefused)
            assertTrue(dev.refused.isEmpty())
            assertEquals("the pairing code survives a forged bye", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", dev.pendingCode())
        }
    }

    @Test fun aSignedByeAfterTheHostProofIsTheDesksWord() {
        val desk = p256()
        val dev = FakeCred(kid(desk.public.encoded))
        val hello = deskHello(desk, signHost(desk, DeviceProto.hostPayload(cn, sn)))
        val r = run(dev, hello, signedBye(desk, "code"))
        assertTrue(r.exceptionOrNull() is DeviceProto.DeskRefused)
        assertEquals(listOf(DeviceProto.Refusal.Code), dev.refused)
        assertEquals(null, dev.pendingCode())
    }

    @Test fun aGenuineDeskLinksAndSpendsTheCode() {
        val desk = p256()
        val dev = FakeCred(kid(desk.public.encoded))
        val hello = deskHello(desk, signHost(desk, DeviceProto.hostPayload(cn, sn)))
        val linked = run(dev, hello, mapOf("t" to "ready", "kid" to dev.kid)).getOrThrow()
        assertEquals(3L, linked.proto)
        assertTrue(linked.usedCode)
        // The desk's hello nonce is the link nonce `authe`'s proof signs.
        assertArrayEquals(sn, linked.serverNonce)
        assertEquals("desk", dev.readyOn)
        assertEquals(null, dev.pendingCode())
    }
}
