package org.kundakarlab.nimsresults

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectedRestPdfTest {
    private val cr = "000000000000001"
    private val other = "000000000000002"
    private val req = "LAB-014/2"
    private val header = "CR No: $cr\nRequisition No: $req"

    @Test fun acceptsTheSamePatientOnEveryPageAndOneDocumentRequisition() {
        assertTrue(SelectedRestPdf.verifiedIdentity(listOf(header, "CR No: $cr"), cr, req))
    }

    @Test fun rejectsPageWithoutPatientLabelOrWithConflictingPatient() {
        assertFalse(SelectedRestPdf.verifiedIdentity(listOf(header, "No patient label"), cr, req))
        assertFalse(SelectedRestPdf.verifiedIdentity(listOf(header, "CR No: $other"), cr, req))
        assertFalse(SelectedRestPdf.verifiedIdentity(listOf(header, "CR No: $cr\nCR No: $other"), cr, req))
    }

    @Test fun rejectsAbsentOrConflictingRequisitionsAndInvalidInputs() {
        assertFalse(SelectedRestPdf.verifiedIdentity(listOf("CR No: $cr"), cr, req))
        assertFalse(SelectedRestPdf.verifiedIdentity(listOf(header, "CR No: $cr\nReqDNo: LAB-999"), cr, req))
        assertFalse(SelectedRestPdf.validReq("X/../Y"))
        assertFalse(SelectedRestPdf.validCr("123"))
    }
}
