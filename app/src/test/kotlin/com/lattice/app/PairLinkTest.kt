package com.lattice.app

import com.lattice.app.PairLinks.Decision
import com.lattice.app.PairLinks.Reason
import com.lattice.app.PairLinks.Stored
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairLinkTest {
    private val code = "ABCD-EFGH-IJKL-MNOP"
    private val norm = "ABCDEFGHIJKLMNOP"
    private val none = Stored("", "nixos-1.tailb7f992.ts.net")
    private fun link(q: String) = "lattice://pair?$q"
    private fun refuse(raw: String?, stored: Stored = none): Reason =
        (PairLinks.decide(raw, stored) as Decision.Refuse).reason

    @Test fun firstPairingAsksWithTheParsedHost() {
        val d = PairLinks.decide(link("v=1&code=$code&host=desk.tail.ts.net&lan=192.168.1.5,10.0.0.2&vrfy=4905"), none)
        d as Decision.ConfirmFirst
        assertEquals("desk.tail.ts.net", d.link.host)
        assertEquals(norm, d.link.code)
        assertEquals(listOf("192.168.1.5", "10.0.0.2"), d.link.lan)
        assertEquals(listOf("desk.tail.ts.net", "192.168.1.5", "10.0.0.2"), d.link.candidates)
        assertEquals(4905, d.link.vrfyPort)
    }

    @Test fun lanOnlyLinkUsesTheFirstLanAddress() {
        val d = PairLinks.decide(link("code=$code&lan=192.168.1.5"), none) as Decision.ConfirmFirst
        assertEquals("192.168.1.5", d.link.host)
        assertEquals("", d.link.tailnetHost)
        assertEquals(MainActivity.DEFAULT_VRFY_PORT, d.link.vrfyPort)
    }

    @Test fun pairedElsewhereAsksToReplace() {
        val d = PairLinks.decide(link("code=$code&host=evil.example.com"), Stored(norm, "desk.tail.ts.net"))
        d as Decision.ConfirmReplace
        assertEquals("desk.tail.ts.net", d.oldHost)
        assertEquals("evil.example.com", d.link.host)
    }

    @Test fun sameHostNewCodeAsksToReplace() {
        val d = PairLinks.decide(link("code=QRSTUVWXYZ234567&host=desk.tail.ts.net"), Stored(norm, "desk.tail.ts.net"))
        assertTrue(d is Decision.ConfirmReplace)
    }

    @Test fun sameCodeAndHostIsANoOp() {
        val d = PairLinks.decide(link("code=${code.lowercase()}&host=desk.tail.ts.net"), Stored(norm, "desk.tail.ts.net"))
        assertEquals(Decision.NoOp("desk.tail.ts.net"), d)
    }

    @Test fun missingOrShortCodeIsRefused() {
        assertEquals(Reason.MissingCode, refuse(link("host=desk")))
        assertEquals(Reason.MissingCode, refuse(link("code=&host=desk")))
        assertEquals(Reason.BadCode, refuse(link("code=ABC&host=desk")))
        assertEquals(Reason.BadCode, refuse(link("code=!!!!!!!!!!!!!!!!!!!!&host=desk")))
    }

    @Test fun noHostIsRefused() {
        assertEquals(Reason.NoHost, refuse(link("code=$code")))
        assertEquals(Reason.NoHost, refuse(link("code=$code&host=&lan=")))
    }

    @Test fun whitespaceAndControlCharactersInAHostAreRefused() {
        for (h in listOf("desk%20evil", "%20desk", "desk%0A", "desk%00", "desk%09x", "desk+evil", "a/b", "a@b", "-desk", ".desk", "d%C3%A9sk"))
            assertEquals(h, Reason.BadHost, refuse(link("code=$code&host=$h")))
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=desk&lan=192.168.1.5,%20")))
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=desk&lan=192.168.1.5,")))
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=" + "a".repeat(254))))
    }

    @Test fun badEscapesAreRefused() {
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=desk%2")))
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=desk%zz")))
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=desk%+1")))
    }

    @Test fun badPortIsRefused() {
        for (p in listOf("", "0", "65536", "-1", "49o5", "4905 "))
            assertEquals(p, Reason.BadPort, refuse(link("code=$code&host=desk&vrfy=$p")))
    }

    @Test fun otherLinksAreNotPairLinks() {
        for (u in listOf(null, "", "lattice:pair?code=$code&host=d", "lattice://unpair?code=$code&host=d",
            "https://pair?code=$code&host=d", "lattice://pair/x?code=$code&host=d", "lattice://pairing?code=$code&host=d"))
            assertEquals(u.toString(), Reason.NotPairLink, refuse(u))
    }

    @Test fun firstParameterWinsAndIpv6IsAHost() {
        val d = PairLinks.decide(link("code=$code&host=good.ts.net&host=evil.com"), none) as Decision.ConfirmFirst
        assertEquals("good.ts.net", d.link.host)
        val v6 = PairLinks.decide(link("code=$code&lan=fd7a%3A115c%3A%3A1"), none) as Decision.ConfirmFirst
        assertEquals("fd7a:115c::1", v6.link.host)
    }

    @Test fun validHost() {
        assertTrue(PairLinks.validHost("nixos-1.tailb7f992.ts.net"))
        assertTrue(PairLinks.validHost("192.168.1.5"))
        assertFalse(PairLinks.validHost(""))
        assertFalse(PairLinks.validHost("a b"))
        assertFalse(PairLinks.validHost("a​b"))
    }

    @Test fun aStagedPairingGoesStaleAfterTwoMinutesAway() {
        assertFalse(PairGate.isStale(0L, PairGate.STALE_MS))
        assertTrue(PairGate.isStale(0L, PairGate.STALE_MS + 1))
        PairGate.stage(Decision.ConfirmFirst(PairLinks.Link(norm, "d", "d", emptyList(), 4905)))
        PairGate.onBackground(1_000L)
        PairGate.onForeground(1_000L + 60_000L)
        assertTrue(PairGate.staged.value != null)
        PairGate.onBackground(2_000L)
        PairGate.onForeground(2_000L + PairGate.STALE_MS + 1)
        assertEquals(null, PairGate.staged.value)
    }
}
