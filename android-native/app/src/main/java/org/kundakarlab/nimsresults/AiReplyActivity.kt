package org.kundakarlab.nimsresults

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** An explicitly shared, untrusted AI reply. Never opens links or writes HIS data. */
class AiReplyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val incoming = runCatching { readPlainText(intent) }.getOrNull()
        val review = incoming?.let(AiHandoffBroker::preview)
        if (incoming == null || review == null) {
            Toast.makeText(this, "No matching active NIMS handoff. Nothing was saved.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val previewText = buildString {
            appendLine("Current NIMS patient: ${review.patient.name.ifBlank { "Not recorded" }}")
            appendLine("Age: ${review.patient.age.ifBlank { "Unknown" }} · Sex: ${review.patient.sex.ifBlank { "Unknown" }}")
            appendLine("CR: ${review.review.ticket.binding.cr}")
            appendLine()
            appendLine("Exact rows sent:")
            review.review.ticket.rows.forEach { appendLine(it) }
            appendLine()
            appendLine("Unverified AI text:")
            appendLine(review.review.text)
            appendLine()
            append("Check the patient and content yourself. A matching code does not verify clinical identity.")
        }
        val view = TextView(this).apply {
            val padding = (16 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
            this.text = previewText
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Review unverified AI text")
            .setView(ScrollView(this).apply { addView(view) })
            .setPositiveButton("Keep for this session") { _, _ ->
                val saved = AiHandoffBroker.accept(incoming)
                Toast.makeText(this, if (saved) "Kept for this session. Open NIMS Results to view."
                    else "NIMS handoff expired or changed. Nothing was saved.", Toast.LENGTH_LONG).show()
                finish()
            }
            .setNegativeButton("Discard") { _, _ ->
                AiHandoffBroker.discard(incoming)
                finish()
            }
            .setOnCancelListener {
                AiHandoffBroker.discard(incoming)
                finish()
            }
            .show()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun readPlainText(source: Intent?): String? {
        if (source?.action != Intent.ACTION_SEND || source.type != "text/plain" ||
            source.data != null || source.hasExtra(Intent.EXTRA_STREAM)) return null
        val raw = source.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() ?: return null
        if (raw.length > AiReturnGuard.MAX_REPLY_CHARS) return null
        source.clipData?.let { clip ->
            if (clip.itemCount != 1) return null
            val item = clip.getItemAt(0)
            if (item.uri != null || item.intent != null || item.text?.toString() != raw) return null
        }
        return raw
    }
}
