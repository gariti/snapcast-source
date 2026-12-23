package com.lattice.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkGateTest {
    private val code = "ABCDEFGHIJKLMNOP"

    @Test fun aPairedDeskIsLinkedWhateverNotificationAccessSays() {
        // The grant is not even an input: a code or a device key is enough.
        assertTrue(LinkGate.desk("desk.ts.net", code, devicePaired = false))
        assertTrue(LinkGate.desk("desk.ts.net", "abcd-efgh-ijkl-mnop", devicePaired = false))
        assertTrue(LinkGate.desk("desk.ts.net", "", devicePaired = true))
    }

    @Test fun noPairingOrNoAddressIsNoLink() {
        // The default host is stored on first launch, so a host alone is not a pairing.
        assertFalse(LinkGate.desk("desk.ts.net", "", devicePaired = false))
        assertFalse(LinkGate.desk("", code, devicePaired = false))
        assertFalse(LinkGate.desk(" ", "", devicePaired = true))
    }

    @Test fun aHalfTypedCodeIsNotAPairing() {
        // Every keystroke of a typed code is stored.
        assertFalse(LinkGate.desk("desk.ts.net", "A", devicePaired = false))
        assertFalse(LinkGate.desk("desk.ts.net", "ABCD-EFGH-IJKL-MNO", devicePaired = false))
    }

    @Test fun theMusicDeskNeedsNotificationAccess() {
        assertTrue(LinkGate.musicDesk(stored = true, notificationAccess = true))
        assertFalse(LinkGate.musicDesk(stored = true, notificationAccess = false))
        assertFalse(LinkGate.musicDesk(stored = false, notificationAccess = true))
    }
}
