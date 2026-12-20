package org.kundakarlab.nimsresults

internal object NimsChatHandoff {
    private const val MAX_ROWS = 40
    private val valuePattern = Regex("""[<>≤≥]?[+-]?\d{1,8}(?:[.,]\d{1,6})?(?:[eE][+-]?\d{1,3})?""")

    fun rows(results: List<LabResult>): List<String> =
        results.asSequence().mapNotNull { row ->
            val value = row.valueText.trim()
            if (!valuePattern.matches(value)) return@mapNotNull null
            val time = when {
                row.collectionDateTime.isNotBlank() -> "collected " + field(row.collectionDateTime, 32)
                row.reportedDate.isNotBlank() -> "reported " + field(row.reportedDate, 32)
                row.date.isNotBlank() -> "source date " + field(row.date, 32)
                else -> return@mapNotNull null
            }
            val label = field(row.parameter.ifBlank { row.test }, 100)
            if (label.isBlank()) return@mapNotNull null
            listOf(time, label, value, field(row.unit, 30)).joinToString(" | ")
        }.take(MAX_ROWS).toList()

    fun prompt(rows: List<String>, question: String): String = buildString {
        appendLine("Interpret these selected NIMS lab results, not the full chart. Preserve the date labels and units. Flag missing clinical context and do not infer absent results.")
        question.trim().take(500).takeIf { it.isNotBlank() }?.let {
            appendLine("Clinical question: $it")
        }
        appendLine("Date | Test | Result | Unit")
        append(rows.joinToString("\n"))
    }

    private fun field(value: String, limit: Int): String =
        value.replace(Regex("""[\s|]+"""), " ").trim().take(limit)
}
