package org.kundakarlab.nimsresults

/** UI-thread only. Never persist or log a pending patient lookup. */
internal class LoginContinuation {
    private var owner = ""
    private var patient = ""
    private var generation = 0L
    val pending get() = owner.isNotEmpty()

    fun clear() {
        owner = ""
        patient = ""
        generation++
    }

    fun arm(request: String, cr: String, input: String) {
        clear()
        if (request.isNotBlank() && cr == input && exactCr(cr) != null) {
            owner = request
            patient = cr
        }
    }

    fun beginCheck(): Long = ++generation
    fun current(check: Long) = check == generation

    fun consume(check: Long, connected: Boolean, request: String, cr: String, input: String): Boolean {
        if (!current(check)) return false
        val resume = connected && pending && request == owner && patient == cr && patient == input
        clear()
        return resume
    }

    companion object {
        fun loginRequired(message: String): Boolean {
            val reason = message.trim().trimEnd('.').lowercase()
            return reason in setOf("nims authentication required", "authentication required",
                "session expired", "nims session expired", "session has expired",
                "invalid session", "nims login required", "please login again")
        }

        fun exactCr(text: CharSequence?): String? {
            if (text == null || text.length != 15) return null
            return text.toString().takeIf { value -> value.all { it in '0'..'9' } }
        }
    }
}
