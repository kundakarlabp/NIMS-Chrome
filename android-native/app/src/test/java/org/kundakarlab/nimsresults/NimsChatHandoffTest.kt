package org.kundakarlab.nimsresults

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NimsChatHandoffTest {
    private val result = LabResult(
        id = "internal-row", test = "Renal panel", parameter = "Creatinine",
        date = "source-date", valueText = "1.7", unit = "mg/dL",
        collectionDateTime = "2026-12-01", accessionNumber = "private-accession",
        sourceRow = "private-source-row"
    )

    @Test fun usesLabelledDateAndDoesNotExportSourceIdentifiers() {
        val rows = NimsChatHandoff.rows(listOf(result))
        assertEquals(listOf("collected 2026-12-01 | Creatinine | 1.7 | mg/dL"), rows)
        val prompt = NimsChatHandoff.prompt(rows, "  Compare renal function  ")
        assertTrue(prompt.contains("Clinical question: Compare renal function"))
        assertFalse(prompt.contains("private-accession"))
        assertFalse(prompt.contains("private-source-row"))
    }

    @Test fun excludesNarrativeAndUndatedRowsAndCapsPreview() {
        val rows = NimsChatHandoff.rows(listOf(result.copy(valueText = "narrative"),
            result.copy(collectionDateTime = "", date = "")) + List(41) { result })
        assertEquals(40, rows.size)
    }
}
