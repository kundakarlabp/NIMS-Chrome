package org.kundakarlab.nimsresults

import org.junit.Assert.*
import org.junit.Test

class LoginContinuationTest {
    private val cr = "000000000000001"
    private val other = "000000000000002"

    @Test fun onlyExplicitExpiryTriggersLogin() {
        assertTrue(LoginContinuation.loginRequired("NIMS authentication required."))
        assertTrue(LoginContinuation.loginRequired("Session expired"))
        for (reason in listOf("Authentication handshake failed", "Login server unavailable",
            "Session check timed out", "403 access denied", "NIMS login page did not load"))
            assertFalse(LoginContinuation.loginRequired(reason))
    }

    @Test fun exactSelectionOnly() {
        assertEquals(cr, LoginContinuation.exactCr(cr))
        assertEquals(other, LoginContinuation.exactCr(other))
        listOf(null, "", cr.drop(1), " $cr", "$cr\n", "CR $cr", "$cr $other",
            "https://example.invalid/$cr", "０".repeat(15)).forEach {
            assertNull(LoginContinuation.exactCr(it))
        }
    }

    @Test fun verifiedMatchResumesOnce() {
        val state = LoginContinuation()
        state.arm("a", cr, cr)
        val check = state.beginCheck()
        assertTrue(state.consume(check, true, "a", cr, cr))
        assertFalse(state.consume(check, true, "a", cr, cr))
        assertFalse(state.pending)
    }

    @Test fun staleCallbackCannotConsumeReplacement() {
        val state = LoginContinuation()
        state.arm("a", cr, cr)
        val old = state.beginCheck()
        state.clear()
        state.arm("b", other, other)
        val fresh = state.beginCheck()
        assertFalse(state.consume(old, true, "a", cr, cr))
        assertTrue(state.consume(fresh, true, "b", other, other))
    }

    @Test fun cancelledOrChangedLookupCannotResume() {
        for (failure in listOf("cancel", "failed", "request", "active", "input")) {
            val state = LoginContinuation()
            state.arm("a", cr, cr)
            val check = state.beginCheck()
            if (failure == "cancel") state.clear()
            assertFalse(state.consume(check, failure != "failed",
                if (failure == "request") "b" else "a",
                if (failure == "active") other else cr,
                if (failure == "input") other else cr))
            assertFalse(state.consume(state.beginCheck(), true, "a", cr, cr))
        }
    }
}
