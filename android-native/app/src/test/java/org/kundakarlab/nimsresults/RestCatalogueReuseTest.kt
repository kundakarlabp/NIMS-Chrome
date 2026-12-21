package org.kundakarlab.nimsresults

import org.junit.Assert.*
import org.junit.Test

class RestCatalogueReuseTest {
    private val cr = "123450000000001"

    @Test fun onePayloadSupportsSelectionAndLaterAuthenticatedIndexing() {
        val parsed = SelectedRestPdf.parseCatalogue(
            """[{"reqdno":"LAB-1","testname":"Culture","reportdate":"2026-12-21"}]""", cr)
        assertEquals("LAB-1", parsed.candidates.single().requisition)
        assertTrue(ReportPayloadParser.parseRest(parsed.payload, cr).isEmpty())
        assertEquals("nims_rest_reportList_context", ReportPayloadParser.parseRest(
            parsed.payload, cr, verifiedPatientContext = true).single().sourceTag)
    }

    @Test fun duplicateRequisitionsAreNotSelectable() {
        val parsed = SelectedRestPdf.parseCatalogue(
            """[{"reqdno":"LAB-1","testname":"A"},{"reqdno":"LAB-1","testname":"B"}]""", cr)
        assertTrue(parsed.candidates.isEmpty())
    }

    @Test(expected = IdentityMismatchException::class)
    fun refusesExplicitOtherPatient() {
        SelectedRestPdf.parseCatalogue(
            """[{"crNo":"123450000000002","reqdno":"LAB-1","testname":"A"}]""", cr)
    }
}
