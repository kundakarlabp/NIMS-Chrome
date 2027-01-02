package org.kundakarlab.nimsresults

import java.security.MessageDigest
import java.util.UUID

/**
 * One in-memory, single-use handoff. A reference correlates a response; it does
 * not authenticate its author or prove that its clinical content is correct.
 * This object is never persisted, logged, or sent the CR to ChatGPT.
 */
internal class AiReturnGuard(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val newReference: () -> String = { UUID.randomUUID().toString().replace("-", "") }
) {
    data class Binding(val requestId: String, val cr: String, val rowsDigest: String)
    data class Ticket(
        val reference: String, val binding: Binding, val rows: List<String>, val expiresAt: Long
    )
    data class Review(val ticket: Ticket, val text: String)

    private var pending: Ticket? = null

    fun issue(requestId: String, cr: String, rows: List<String>): String {
        clear()
        require(requestId.isNotBlank() && LoginContinuation.exactCr(cr) != null && rows.isNotEmpty())
        val reference = newReference()
        require(reference.matches(Regex("[a-f0-9]{32}")))
        pending = Ticket(reference, binding(requestId, cr, rows), rows.toList(), now() + LIFETIME_MS)
        return reference
    }

    fun clear() { pending = null }

    fun review(input: String, current: Binding): Review? {
        val ticket = pending ?: return null
        if (now() >= ticket.expiresAt) { clear(); return null }
        if (ticket.binding != current || input.length > MAX_REPLY_CHARS ||
            RETURN_INSTRUCTION in input) return null
        val lines = input.trim().lines()
        val marker = Regex("NIMS_REVIEW_REF: ([a-f0-9]{32})")
        val markers = lines.mapNotNull { marker.matchEntire(it.trim())?.groupValues?.get(1) }
        if (markers.size != 1 || markers.single() != ticket.reference) return null
        val body = lines.filterNot { marker.matches(it.trim()) }.joinToString("\n").trim()
        if (body.isBlank()) return null
        return Review(ticket, body)
    }

    fun consume(input: String, current: Binding): Review? {
        val result = review(input, current) ?: return null
        clear()
        return result
    }

    companion object {
        const val LIFETIME_MS = 10 * 60 * 1000L
        const val MAX_REPLY_CHARS = 16_000
        const val RETURN_INSTRUCTION = "For an optional return to NIMS Results,"

        fun withReturnInstruction(prompt: String, reference: String): String {
            require(reference.matches(Regex("[a-f0-9]{32}")))
            return prompt + "\n\n" + RETURN_INSTRUCTION +
                " include this exact line once in your answer (it is not a patient ID):" +
                "\nNIMS_REVIEW_REF: $reference"
        }

        fun lockAllowsReturn(enabled: Boolean, unlocked: Boolean, stoppedAt: Long, now: Long): Boolean =
            unlocked && (!enabled || stoppedAt == 0L ||
                (now >= stoppedAt && now - stoppedAt < 120_000L))

        // Inventory may arrive after sharing and replace the bundle wrapper.
        // A new result batch or different patient must still invalidate it.
        fun sameClinicalSnapshot(original: ClinicalBundle, current: ClinicalBundle): Boolean =
            original.patient == current.patient && original.results === current.results

        fun binding(requestId: String, cr: String, rows: List<String>): Binding {
            val digest = MessageDigest.getInstance("SHA-256")
            rows.forEach { row ->
                val bytes = row.toByteArray(Charsets.UTF_8)
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            return Binding(requestId, cr, hex)
        }
    }
}
