package org.kundakarlab.nimsresults

import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference

/** Main-thread only. No patient data or replies are persisted or sent by this broker. */
internal object AiHandoffBroker {
    private val guard = AiReturnGuard()
    private val handler = Handler(Looper.getMainLooper())
    private var expiry: Runnable? = null
    private var owner: WeakReference<MainActivity>? = null
    private var snapshot: ClinicalBundle? = null
    private var binding: AiReturnGuard.Binding? = null
    data class Preview(val review: AiReturnGuard.Review, val patient: PatientInfo)

    fun begin(activity: MainActivity, current: ClinicalBundle, request: String, cr: String,
              rows: List<String>): String {
        clear()
        check(activity.aiHandoffCurrent(current, request))
        val ref = guard.issue(request, cr, rows)
        owner = WeakReference(activity)
        snapshot = current
        binding = AiReturnGuard.binding(request, cr, rows)
        expiry = Runnable { clear() }.also { handler.postDelayed(it, AiReturnGuard.LIFETIME_MS) }
        return ref
    }

    // A second MainActivity must not keep a handoff bound to the old screen.
    fun newMainInstance() { clear() }

    fun cancel(activity: MainActivity) {
        if (owner?.get() === activity) clear()
    }

    private fun clear() {
        expiry?.let(handler::removeCallbacks)
        expiry = null
        guard.clear()
        owner = null
        snapshot = null
        binding = null
    }

    private fun validOwner(): MainActivity? {
        val activity = owner?.get() ?: return null
        val current = snapshot ?: return null
        val request = binding?.requestId ?: return null
        return activity.takeIf { it.aiHandoffCurrent(current, request) }
    }

    fun preview(text: String): Preview? {
        if (validOwner() == null) { clear(); return null }
        val patient = snapshot?.patient ?: return null
        val review = binding?.let { guard.review(text, it) } ?: return null
        return Preview(review, patient)
    }

    fun discard(text: String) {
        if (preview(text) != null) clear()
    }

    fun accept(text: String): Boolean {
        val activity = validOwner() ?: run { clear(); return false }
        val active = binding ?: return false
        val review = guard.consume(text, active) ?: return false
        val saved = activity.keepAiSummary(active.requestId, review.text)
        clear()
        return saved
    }
}
