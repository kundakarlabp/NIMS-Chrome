package org.kundakarlab.nimsresults

import org.junit.Assert.*
import org.junit.Test

class CompactLabRowsTest {
    private fun value(id: String, day: String, result: String = "4.1") =
        LabResult(id, "Electrolytes", "Potassium", day, result,
            numericValue = result.toDouble(), unit = "mmol/L",
            collectionDateTime = "$day 08:00", specimenType = "Serum",
            accessionNumber = id, reportStage = "Final")

    @Test fun comparesOneUnambiguousPreviousSample() {
        val older = value("A", "2026-12-19")
        val newer = value("B", "2026-12-20")
        val item = CompactLabRows.build(listOf(older, newer)).single()
        assertEquals(listOf(newer), item.latest)
        assertEquals(older, item.prior)
    }

    @Test fun separateSameDaySamplesAreNotAConflictOrATrendPoint() {
        val first = value("A", "2026-12-20")
        val second = value("B", "2026-12-20", "4.8")
        val item = CompactLabRows.build(listOf(first, second, value("C", "2026-12-19"))).single()
        assertEquals(2, item.latest.size)
        assertFalse(item.sourceConflict)
        assertNull(item.prior)
    }

    @Test fun sameAccessionWithDifferentValuesNeedsSourceReview() {
        val first = value("A", "2026-12-20")
        val other = first.copy(id = "alternative", valueText = "4.8", numericValue = 4.8)
        assertTrue(CompactLabRows.build(listOf(first, other)).single().sourceConflict)
    }

    @Test fun noComparisonWhenUnitsOrDateProvenanceDiffer() {
        val older = value("A", "2026-12-19").copy(collectionDateTime = "")
        val newer = value("B", "2026-12-20")
        assertNull(CompactLabRows.build(listOf(older, newer)).single().prior)
        assertEquals(2, CompactLabRows.build(listOf(older.copy(unit = "mg/dL"), newer)).size)
    }

    @Test fun aSeparateSameDaySampleCannotHideAConflict() {
        val first = value("A", "2026-12-20")
        val other = first.copy(id = "other", valueText = "4.8", numericValue = 4.8)
        val separate = value("B", "2026-12-20")
        val item = CompactLabRows.build(listOf(first, separate, other)).single()
        assertTrue(item.sourceConflict)
        assertEquals(3, item.latest.size)
        assertEquals(1, item.byCollectionDay.size)
    }

    @Test fun exactCopiesCollapseButSeparateStagesAndUnknownSpecimensDoNot() {
        val first = value("A", "2026-12-20")
        val duplicate = first.copy(id = "duplicate")
        val corrected = first.copy(reportStage = "Corrected", valueText = "4.5")
        val unknown = first.copy(accessionNumber = "", specimenType = "")
        assertEquals(2, CompactLabRows.build(listOf(first, duplicate, corrected)).single().latest.size)
        assertEquals(2, CompactLabRows.build(listOf(unknown, unknown.copy(id = "unknown-copy"))).single().latest.size)
    }

    @Test fun reportedDateDoesNotBecomeACollectionDate() {
        val item = value("A", "2026-12-20").copy(collectionDateTime = "", reportedDate = "2026-12-20")
        val group = CompactLabRows.build(listOf(item)).single()
        assertEquals(listOf(item), group.latest)
        assertTrue(group.byCollectionDay.isEmpty())
    }
}
