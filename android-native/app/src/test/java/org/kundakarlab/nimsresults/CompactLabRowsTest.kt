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
}
