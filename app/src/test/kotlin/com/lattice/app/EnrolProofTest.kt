package com.lattice.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** `authe`'s proof of possession ([EnrolProof]): the exact bytes, and a round trip. */
class EnrolProofTest {

    private val nonce = ByteArray(16) { 0x02 }
    private val kid = "0123456789abcdef"

    @Test fun thePayloadIsPinnedByteForByte() {
        val expected = "lattice-authe-v1".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0) +
            ByteArray(16) { 0x02 } +
            byteArrayOf(0x30, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x61, 0x62, 0x63, 0x64, 0x65, 0x66)
        val got = EnrolProof.payload(nonce, kid)
        assertArrayEquals(expected, got)
        assertTrue(got.size == 16 + 1 + 16 + 16)
    }

    @Test fun aBadNonceOrKidIsRefused() {
        for (bad in listOf(ByteArray(15), ByteArray(17), ByteArray(32))) {
            assertTrue(runCatching { EnrolProof.payload(bad, kid) }.isFailure)
        }
        for (bad in listOf("0123456789ABCDEF", "0123456789abcde", "0123456789abcdef0", "0123456789abcdeg", "")) {
            assertTrue(bad, runCatching { EnrolProof.payload(nonce, bad) }.isFailure)
        }
    }

    @Test fun aSoftwareP256KeyRoundTrips() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val pop = Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private); update(EnrolProof.payload(nonce, kid)); sign()
        }
        fun verifies(n: ByteArray, k: String) = Signature.getInstance("SHA256withECDSA").run {
            initVerify(kp.public); update(EnrolProof.payload(n, k)); verify(pop)
        }
        assertTrue(verifies(nonce, kid))
        // Another link's nonce, or another kid, and the proof is worthless.
        assertFalse(verifies(ByteArray(16) { 0x03 }, kid))
        assertFalse(verifies(nonce, "fedcba9876543210"))
    }
}
