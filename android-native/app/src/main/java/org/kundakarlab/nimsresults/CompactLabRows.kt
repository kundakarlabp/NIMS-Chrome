package org.kundakarlab.nimsresults

import java.time.LocalDate
import java.util.Locale

/** Read-only projection. Same-day observations remain visible individually. */
internal object CompactLabRows {
    const val COMPARISON_PAGE_SIZE = 4

    enum class DateRange(val label: String, val maximum: Int?) {
        FOUR("4 dates", 4), SEVEN("7 dates", 7), ALL("All dates", null)
    }

    data class DateWindow(val days: List<LocalDate>, val page: Int, val start: Int, val total: Int)

    /** The limit counts distinct collection dates, never a rolling calendar interval. */
    fun dateWindow(newestFirst: List<LocalDate>, range: DateRange, requestedPage: Int): DateWindow {
        val total = minOf(newestFirst.size, range.maximum ?: newestFirst.size)
        val page = requestedPage.coerceIn(0, (total - 1).coerceAtLeast(0) / COMPARISON_PAGE_SIZE)
        val start = page * COMPARISON_PAGE_SIZE
        return DateWindow(newestFirst.subList(start, minOf(total, start + COMPARISON_PAGE_SIZE)),
            page, start, total)
    }

    data class Row(val label: String, val latest: List<LabResult>, val prior: LabResult?,
        val history: List<LabResult>) {
        val byCollectionDay = history.mapNotNull { sample ->
            collectionDate(sample)?.let { it to sample }
        }.groupBy({ it.first }, { it.second })
        val sourceConflict: Boolean get() = hasConflict(latest)
    }

    fun hasConflict(rows: List<LabResult>): Boolean = rows.mapNotNull { row ->
        eventIdentity(row)?.let { it to row }
    }.groupBy({ it.first }, { it.second }).values.any { event ->
        event.map { it.valueText.trim() }.distinct().size > 1
    }

    private fun collapseExactDuplicates(rows: List<LabResult>): List<LabResult> {
        val seen = mutableSetOf<List<String>>()
        return rows.filter { row ->
            val key = eventIdentity(row) ?: return@filter true
            seen.add(key + listOf(row.valueText.trim(), row.refRange, row.abnormal))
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
        val groups = collapseExactDuplicates(history).groupBy(::explicitDate)
        val dates = groups.keys.filterNotNull().sortedDescending()
        val latest = dates.firstOrNull()?.let { groups.getValue(it) }.orEmpty()
        val current = latest.singleOrNull()
        val previous = dates.getOrNull(1)?.let { groups.getValue(it).singleOrNull() }
        val prior = previous?.takeIf {
            current != null && current.numericValue != null && it.numericValue != null &&
                current.specimenType.isNotBlank() && current.unit.isNotBlank() &&
                current.reportStage.isNotBlank() && norm(current.reportStage) == norm(it.reportStage) &&
                collectionDate(current) != null && collectionDate(it) != null &&
                collectionDate(it)!! < collectionDate(current)!! &&
                current.laboratory.trim() == it.laboratory.trim()
        }
        val first = latest.firstOrNull() ?: history.first()
        Row(first.parameter.ifBlank { first.test }, latest, prior,
            dates.flatMap { groups.getValue(it) } + groups[null].orEmpty())
    }

    /** A change summary compares the same patient snapshots only. Old results
     * newly recovered from a wider history are not labelled newly reported. */
    fun changeSummary(before: List<LabResult>, after: List<LabResult>, previousFetch: Long): String {
        if (before.isEmpty()) return ""
        fun grouped(rows: List<LabResult>) = rows.mapNotNull { row ->
            eventIdentity(row)?.let { identity -> (listOf(norm(row.test), norm(row.parameter)) + identity) to row }
        }.groupBy({ it.first }, { it.second }).mapValues { (_, rows) -> collapseExactDuplicates(rows) }
        val previous = grouped(before)
        val previousDay = java.time.Instant.ofEpochMilli(previousFetch)
            .atZone(java.time.ZoneId.of("Asia/Kolkata")).toLocalDate()
        var added = 0
        var changed = 0
        var conflicts = 0
        grouped(after).forEach { (key, values) ->
            val current = values.singleOrNull()
            val old = previous[key]?.singleOrNull()
            if (hasConflict(values)) conflicts++
            else if (current != null && old != null &&
                current.valueText.trim() != old.valueText.trim()) changed++
            else if (current != null && key !in previous &&
                RecentReportDates.parse(current.reportedDate)?.let { !it.isBefore(previousDay) } == true) added++
        }
        val labels = listOfNotNull(
            if (added > 0) "$added newly seen" else null,
            if (changed > 0) "$changed changed" else null,
            if (conflicts > 0) "$conflicts need source review" else null
        )
        return if (labels.isEmpty()) "" else "Since last refresh: " + labels.joinToString(" · ")
    }

    fun collectionDate(row: LabResult): LocalDate? =
        RecentReportDates.parse(row.collectionDateTime)

    fun explicitDate(row: LabResult): LocalDate? =
        RecentReportDates.parse(row.collectionDateTime.ifBlank { row.reportedDate.ifBlank { row.date } })
}
