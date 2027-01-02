package org.kundakarlab.nimsresults

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class AiReturnGuardTest {
    private var time = 1_000L
    private val ref = "a".repeat(32)
    private val guard = AiReturnGuard({ time }, { ref })
    private val cr = "000000000000001"
    private val rows = listOf("collected day 1 | Creatinine | 1.2 | mg/dL")
    private val binding = AiReturnGuard.binding("request-A", cr, rows)
    private val reply = "NIMS_REVIEW_REF: $ref\nUnverified interpretation"

    @Test fun requiresMatchingSingleUseReferenceAndBinding() {
        assertEquals(ref, guard.issue("request-A", cr, rows))
        assertNull(guard.review("no reference", binding))
        assertNull(guard.review(reply + "\nNIMS_REVIEW_REF: $ref", binding))
        assertNull(guard.review(reply, binding.copy(requestId = "request-B")))
        assertNull(guard.review(reply, binding.copy(cr = "000000000000002")))
        assertNull(guard.review(reply, AiReturnGuard.binding("request-A", cr, rows + "different")))
        assertNotNull(guard.review(reply, binding))
        assertEquals("Unverified interpretation", guard.consume(reply, binding)?.text)
        assertNull(guard.consume(reply, binding))
    }

    @Test fun expiresAndClearsOnCancellation() {
        guard.issue("request-A", cr, rows)
        time += AiReturnGuard.LIFETIME_MS
        assertNull(guard.review(reply, binding))
        guard.issue("request-A", cr, rows)
        guard.clear()
        assertNull(guard.review(reply, binding))
    }

    @Test fun rejectsEmptyOversizedAndAmbiguousReplies() {
        guard.issue("request-A", cr, rows)
        assertNull(guard.review("NIMS_REVIEW_REF: $ref", binding))
        assertNull(guard.review(reply + "x".repeat(AiReturnGuard.MAX_REPLY_CHARS), binding))
        assertNull(guard.review("NIMS_REVIEW_REF: " + "b".repeat(32) + "\nText", binding))
    }

    @Test fun digestIncludesRowBoundariesAndOrder() {
        assertNotEquals(AiReturnGuard.binding("a", cr, listOf("ab", "c")),
            AiReturnGuard.binding("a", cr, listOf("a", "bc")))
        assertNotEquals(AiReturnGuard.binding("a", cr, listOf("a", "b")),
            AiReturnGuard.binding("a", cr, listOf("b", "a")))
    }
}
