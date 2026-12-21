package org.kundakarlab.nimsresults

import java.time.LocalDate
import java.util.Locale

/** Read-only projection. Same-day observations remain visible individually. */
internal object CompactLabRows {
    data class Row(val label: String, val latest: List<LabResult>, val prior: LabResult?,
        val history: List<LabResult>) {
        val sourceConflict: Boolean
            get() {
                if (latest.size < 2) return false
                val first = latest.first()
                val identity = eventIdentity(first) ?: return false
                return latest.all { eventIdentity(it) == identity } &&
                    latest.map { it.valueText.trim() }.distinct().size > 1
            }
    }

    private fun norm(value: String) = value.trim().lowercase(Locale.ROOT)
    private fun eventIdentity(row: LabResult): List<String>? {
        val id = row.accessionNumber.ifBlank { row.sampleNumber }
        if (id.isBlank() || row.specimenType.isBlank() || row.collectionDateTime.isBlank() ||
            row.reportStage.isBlank() || row.unit.isBlank()) return null
        return listOf(row.accessionNumber, row.sampleNumber, row.specimenType,
            row.collectionDateTime, row.reportStage, row.unit)
    }

    fun build(rows: List<LabResult>): List<Row> = rows.groupBy {
        listOf(norm(it.test), norm(it.parameter), norm(it.specimenType), it.unit.trim())
    }.values.map { history ->
        val groups = history.groupBy(::explicitDate)
        val dates = groups.keys.filterNotNull().sortedDescending()
        val latest = dates.firstOrNull()?.let { groups.getValue(it) }.orEmpty()
        val current = latest.singleOrNull()
        val previous = dates.getOrNull(1)?.let { groups.getValue(it).singleOrNull() }
        val prior = previous?.takeIf {
            current != null && current.numericValue != null && it.numericValue != null &&
                current.specimenType.isNotBlank() && current.unit.isNotBlank() &&
                current.reportStage.isNotBlank() && norm(current.reportStage) == norm(it.reportStage) &&
                RecentReportDates.parse(current.collectionDateTime) != null &&
                RecentReportDates.parse(it.collectionDateTime) != null &&
                current.laboratory.trim() == it.laboratory.trim()
        }
        val first = latest.firstOrNull() ?: history.first()
        Row(first.parameter.ifBlank { first.test }, latest, prior,
            dates.flatMap { groups.getValue(it) } + groups[null].orEmpty())
    }

    fun explicitDate(row: LabResult): LocalDate? =
        RecentReportDates.parse(row.collectionDateTime.ifBlank { row.reportedDate.ifBlank { row.date } })
}
