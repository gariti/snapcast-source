package com.lattice.app

import com.lattice.app.BackNav.Action
import com.lattice.app.BackNav.Page
import com.lattice.app.BackNav.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackNavTest {
    private fun d(s: State) = BackNav.decide(s)

    @Test fun aDialogClosesFirstAndTheChainStandsAside() {
        for (p in Page.values()) {
            val a = d(State(p, dialog = true, sheet = true, dialOut = true, conversing = true, deskView = true))
            assertEquals(Action.Dialog, a)
            assertFalse(BackNav.handled(a))
        }
    }

    @Test fun thenAnOpenSheet() {
        assertEquals(Action.CloseSheet, d(State(Page.Desk, sheet = true, dialOut = true, deskView = true)))
        assertEquals(Action.CloseSheet, d(State(Page.List, sheet = true)))
    }

    @Test fun thenTheDial() {
        assertEquals(Action.CloseDial, d(State(Page.Session, dialOut = true, conversing = true)))
        assertEquals(Action.CloseDial, d(State(Page.List, dialOut = true)))
    }

    @Test fun thenTheConversation() {
        assertEquals(Action.LeaveConversation, d(State(Page.Session, conversing = true)))
    }

    @Test fun aHelpersViewGoesBackToTheConversation() {
        assertEquals(Action.LeaveHelper, d(State(Page.Session, helper = true)))
        assertEquals(Action.LeaveConversation, d(State(Page.Session, conversing = true, helper = true)))
        assertEquals(Action.ToList, d(State(Page.Desk, helper = true)))
    }

    @Test fun thenTheDesksTerminalOrWebView() {
        assertEquals(Action.LeaveDeskView, d(State(Page.Desk, deskView = true)))
    }

    @Test fun aSessionPageOrTheDeskGoesToTheList() {
        assertEquals(Action.ToList, d(State(Page.Session)))
        assertEquals(Action.ToList, d(State(Page.Desk)))
        assertTrue(BackNav.handled(Action.ToList))
    }

    @Test fun onTheListBackLeavesTheApp() {
        val a = d(State(Page.List))
        assertEquals(Action.Exit, a)
        assertFalse(BackNav.handled(a))
    }

    @Test fun aModeLeftOnAnotherPageDoesNotTrapBack() {
        // A slot that outlives its page (mid-transition) never blocks the turn to the list.
        assertEquals(Action.ToList, d(State(Page.Desk, conversing = true)))
        assertEquals(Action.ToList, d(State(Page.Session, deskView = true)))
        assertEquals(Action.Exit, d(State(Page.List, conversing = true, deskView = true)))
    }

    @Test fun pageKinds() {
        assertEquals(Page.Todo, BackNav.page(SessionLogic.TODO))
        assertEquals(Page.Desk, BackNav.page(SessionLogic.DESK))
        assertEquals(Page.List, BackNav.page(SessionLogic.LIST))
        assertEquals(Page.Session, BackNav.page(SessionLogic.FIRST))
        assertEquals(Page.Session, BackNav.page(9))
    }
}
