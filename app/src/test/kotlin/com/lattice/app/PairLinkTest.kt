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

    @Test fun anotherDeskOffersAddAlongsideReplace() {
        val d = PairLinks.decide(link("code=QRSTUVWXYZ234567&host=nixos-1.tail.ts.net"), Stored(norm, "framework.tail.ts.net"))
        d as Decision.ConfirmReplace
        assertTrue(d.canAdd)
        assertEquals("framework.tail.ts.net", d.oldHost)
    }

    @Test fun thePairedDeskNeverOffersAdd() {
        val d = PairLinks.decide(link("code=QRSTUVWXYZ234567&host=desk.tail.ts.net"), Stored(norm, "desk.tail.ts.net"))
        d as Decision.ConfirmReplace
        assertFalse(d.canAdd)
    }

    @Test fun theMusicDeskScannedAgainIsANoOp() {
        val music = Stored("QRSTUVWXYZ234567", "nixos-1.tail.ts.net", listOf("192.168.0.163"))
        val d = PairLinks.decide(link("code=QRSTUVWXYZ234567&host=nixos-1.tail.ts.net&lan=192.168.0.163"),
            Stored(norm, "framework.tail.ts.net", music = music))
        assertEquals(Decision.NoOp("nixos-1.tail.ts.net"), d)
    }

    @Test fun theMusicDeskWithANewCodeOffersAddAgain() {
        val music = Stored("QRSTUVWXYZ234567", "nixos-1.tail.ts.net")
        val d = PairLinks.decide(link("code=$code&host=nixos-1.tail.ts.net"),
            Stored("ZZZZYYYYXXXXWWWW", "framework.tail.ts.net", music = music))
        d as Decision.ConfirmReplace
        assertTrue(d.canAdd)
    }

    @Test fun sameHostNewCodeAsksToReplace() {
        val d = PairLinks.decide(link("code=QRSTUVWXYZ234567&host=desk.tail.ts.net"), Stored(norm, "desk.tail.ts.net"))
        assertTrue(d is Decision.ConfirmReplace)
    }

    @Test fun sameCodeAndHostIsANoOp() {
        val d = PairLinks.decide(link("code=${code.lowercase()}&host=desk.tail.ts.net"), Stored(norm, "desk.tail.ts.net"))
        assertEquals(Decision.NoOp("desk.tail.ts.net"), d)
        val withLan = PairLinks.decide(link("code=$code&host=desk.tail.ts.net&lan=10.0.0.2,192.168.1.5"),
            Stored(norm, "desk.tail.ts.net", listOf("192.168.1.5", "10.0.0.2")))
        assertEquals(Decision.NoOp("desk.tail.ts.net"), withLan)
    }

    @Test fun sameHostDifferentCodeIsARedReplaceThatSaysTheCodeChanges() {
        val d = PairLinks.decide(link("code=QRSTUVWXYZ234567&host=desk.tail.ts.net"), Stored(norm, "desk.tail.ts.net"))
        d as Decision.ConfirmReplace
        assertTrue(d.sameHost)
        assertTrue(d.codeChanges)
        assertFalse(d.lanChanges)
    }

    @Test fun sameHostAndCodeDifferentLanIsAReplace() {
        val d = PairLinks.decide(link("code=$code&host=desk.tail.ts.net&lan=192.168.1.9"),
            Stored(norm, "desk.tail.ts.net", listOf("192.168.1.5")))
        d as Decision.ConfirmReplace
        assertTrue(d.sameHost)
        assertFalse(d.codeChanges)
        assertTrue(d.lanChanges)
    }

    @Test fun lanKeepsOnlyPrivateAddressesAndListsTheRest() {
        val d = PairLinks.decide(
            link("code=$code&host=desk.tail.ts.net&lan=192.168.1.5,8.8.8.8,10.1.2.3,172.16.0.1,172.32.0.1,169.254.9.9," +
                "100.64.0.1,100.128.0.1,evil.example.com,fe80%3A%3A1,fd00%3A%3A2,2001%3Adb8%3A%3A1,192.168.1.5"),
            none,
        ) as Decision.ConfirmFirst
        assertEquals(listOf("192.168.1.5", "10.1.2.3", "172.16.0.1", "169.254.9.9", "100.64.0.1", "fe80::1", "fd00::2"), d.link.lan)
        assertEquals(listOf("8.8.8.8", "172.32.0.1", "100.128.0.1", "evil.example.com", "2001:db8::1"), d.link.ignored)
        assertEquals(listOf("desk.tail.ts.net") + d.link.lan, d.link.candidates)
    }

    @Test fun aLinkWhoseOnlyLanIsPublicHasNoHost() {
        assertEquals(Reason.NoHost, refuse(link("code=$code&lan=8.8.8.8")))
    }

    @Test fun privateAddressRanges() {
        for (a in listOf("10.0.0.0", "10.255.255.255", "172.16.0.0", "172.31.255.255", "192.168.0.1", "169.254.0.1",
            "100.64.0.0", "100.127.255.255", "fc00::", "fdff:ffff::1", "fe80::", "febf::1"))
            assertTrue(a, PairLinks.privateAddress(a))
        for (a in listOf("9.255.255.255", "11.0.0.0", "172.15.0.1", "172.32.0.0", "192.169.0.1", "169.253.0.1",
            "100.63.255.255", "100.128.0.0", "127.0.0.1", "0.0.0.0", "256.1.1.1", "10.0.0", "010.0.0.1.1",
            "fe00::1", "fec0::1", "2001:db8::1", "::1", "::ffff:10.0.0.1", "fc00:::1", "fc00:1:2:3:4:5:6:7:8", "localhost", "10.0.0.1.nip.io"))
            assertFalse(a, PairLinks.privateAddress(a))
    }

    @Test fun nonCanonicalIpv4SpellingsAreNeverDialled() {
        // inet_aton reads 010 as octal 8, 0x0a as hex, 10.1 and 167772161 as
        // other addresses: each would dial something public.
        val d = PairLinks.decide(
            link("code=$code&host=desk.tail.ts.net&lan=010.0.0.1,10.00.0.1,0x0a.0.0.1,10.1,167772161,1.2.3.4.5"),
            none,
        ) as Decision.ConfirmFirst
        assertEquals(emptyList<String>(), d.link.lan)
        assertEquals(listOf("010.0.0.1", "10.00.0.1", "0x0a.0.0.1", "10.1", "167772161", "1.2.3.4.5"), d.link.ignored)
        assertEquals(listOf("desk.tail.ts.net"), d.link.candidates)
        // A trailing space refuses the whole link.
        assertEquals(Reason.BadHost, refuse(link("code=$code&host=desk&lan=10.0.0.1%20")))
        for (a in listOf("010.0.0.1", "10.00.0.1", "0x0a.0.0.1", "10.1", "167772161", "1.2.3.4.5", "10.0.0.1 ", "fe80::1%wlan0"))
            assertFalse(a, PairLinks.privateAddress(a))
    }

    @Test fun privateAddressesAreStoredCanonically() {
        val d = PairLinks.decide(
            link("code=$code&lan=10.0.0.1,192.168.1.20,100.98.212.49,fe80%3A%3A1,fd7a%3A115c%3Aa1e0%3A%3A1," +
                "FD7A%3A115C%3A00A1%3A0%3A0%3A0%3A0%3A0001,fe80%3A0%3A0%3A0%3A0%3A0%3A0%3A1"),
            none,
        ) as Decision.ConfirmFirst
        assertEquals(listOf("10.0.0.1", "192.168.1.20", "100.98.212.49", "fe80::1", "fd7a:115c:a1e0::1", "fd7a:115c:a1::1"), d.link.lan)
        assertEquals(emptyList<String>(), d.link.ignored)
        assertEquals("10.0.0.1", d.link.host)
        assertEquals("1:0:2::", PairLinks.canonicalAddress("1:0:2:0:0:0:0:0")!!.first)
        assertEquals("::", PairLinks.canonicalAddress("::")!!.first)
    }

    @Test fun theDiallersOwnReadingMustAgree() {
        // A dialler that reads the literal to other bytes drops it to ignored.
        val disagrees = PairLinks.Dialler { _, _ -> false }
        val d = PairLinks.decide(link("code=$code&host=desk.tail.ts.net&lan=10.0.0.1"), none, disagrees) as Decision.ConfirmFirst
        assertEquals(emptyList<String>(), d.link.lan)
        assertEquals(listOf("10.0.0.1"), d.link.ignored)
        // The dialler is asked about the canonical spelling and the range-checked bytes.
        var seen: Pair<String, List<Byte>>? = null
        PairLinks.decide(link("code=$code&lan=FE80%3A%3A0001"), none, PairLinks.Dialler { c, b -> seen = c to b.toList(); true })
        assertEquals("fe80::1", seen!!.first)
        assertEquals(16, seen!!.second.size)
    }

    @Test fun aSecondLinkWhileOneIsStagedLeavesTheFirstStagedAndUnchanged() {
        PairGate.clear()
        val first = PairLinks.decide(link("code=$code&host=desk.tail.ts.net"), none)
        val second = PairLinks.decide(link("code=$code&host=evil.example.com"), none)
        val s1 = PairGate.stage(first)!!
        assertEquals(null, PairGate.stage(second))
        assertEquals(s1, PairGate.staged.value)
        assertTrue(PairGate.busy)
        // An answer bound to another id applies nothing and leaves the ask up.
        assertEquals(null, PairGate.take(s1.id + 1))
        assertEquals(s1, PairGate.staged.value)
        PairGate.cancel(s1.id + 1)
        assertEquals(s1, PairGate.staged.value)
        // The drawn id takes exactly the decision it drew.
        assertEquals(first, PairGate.take(s1.id))
        assertEquals(null, PairGate.staged.value)
        assertEquals(null, PairGate.take(s1.id))
    }

    @Test fun aRestagedAskHasANewIdSoTheOldAnswerCannotApproveIt() {
        PairGate.clear()
        val s1 = PairGate.stage(PairLinks.decide(link("code=$code&host=desk.tail.ts.net"), none))!!
        val red = PairLinks.decide(link("code=$code&host=desk.tail.ts.net"), Stored("QRSTUVWXYZ234567", "other"))
        val s2 = PairGate.restage(s1.id, red)!!
        assertTrue(s2.id != s1.id)
        assertEquals(null, PairGate.take(s1.id))
        assertEquals(red, PairGate.take(s2.id))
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
        PairGate.clear()
        PairGate.stage(Decision.ConfirmFirst(PairLinks.Link(norm, "d", "d", emptyList(), 4905)))
        PairGate.onBackground(1_000L)
        PairGate.onForeground(1_000L + 60_000L)
        assertTrue(PairGate.staged.value != null)
        PairGate.onBackground(2_000L)
        PairGate.onForeground(2_000L + PairGate.STALE_MS + 1)
        assertEquals(null, PairGate.staged.value)
    }
}
