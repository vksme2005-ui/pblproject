package com.twinview.app.imaging

import com.google.gson.Gson
import com.twinview.app.imaging.core.ExtractedField
import com.twinview.app.imaging.core.FieldCandidate
import com.twinview.app.imaging.core.FieldSource
import com.twinview.app.imaging.core.FieldStatus
import com.twinview.app.imaging.core.NameplateField
import com.twinview.app.imaging.core.NameplateReviewLogic
import com.twinview.app.imaging.core.ReviewDecision
import com.twinview.app.imaging.core.ReviewedField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The review screen keeps OCR values and user decisions apart; these rules decide what is recorded. */
class NameplateReviewLogicTest {
    private val now = "2026-12-09T10:00:00Z"
    private val voltage = ExtractedField(NameplateField.VOLTAGE, FieldStatus.EXTRACTED, "415", "V", 0.93f, "415V", "cap-1")
    private val missingSerial = ExtractedField(NameplateField.SERIAL_NUMBER, FieldStatus.NOT_FOUND)
    private val conflict = ExtractedField(
        NameplateField.SPEED_RPM, FieldStatus.CONFLICT, unit = "rpm",
        alternatives = listOf(
            FieldCandidate("1470", "rpm", "1470 RPM", 0.9f, "cap-1"),
            FieldCandidate("1450", "rpm", "1450 RPM", 0.8f, "cap-2"),
        ),
    )

    @Test fun untouchedAndUnconfirmedStaysAnUnverifiedOcrValue() {
        assertNull(NameplateReviewLogic.decide(voltage, "415", confirmed = false, now))
    }

    @Test fun confirmingUnchangedValueIsConfirmed() {
        val r = NameplateReviewLogic.decide(voltage, " 415 ", confirmed = true, now)!!
        assertEquals(ReviewDecision.CONFIRMED, r.decision)
        assertEquals("415", r.value)
        assertEquals("V", r.unit)
        assertEquals(FieldSource.USER, r.source)
        assertEquals("415", r.extractedValue)
        assertEquals(FieldStatus.EXTRACTED, r.extractedStatus)
    }

    @Test fun editedValueIsCorrectedEvenWithoutTheCheckbox() {
        val r = NameplateReviewLogic.decide(voltage, "400", confirmed = false, now)!!
        assertEquals(ReviewDecision.CORRECTED, r.decision)
        assertEquals("400", r.value)
        assertEquals("415", r.extractedValue)
    }

    @Test fun clearingAnExtractedValueIsRejected() {
        val r = NameplateReviewLogic.decide(voltage, "  ", confirmed = true, now)!!
        assertEquals(ReviewDecision.REJECTED, r.decision)
        assertNull(r.value)
    }

    @Test fun typingAMissingFieldIsEntered() {
        val r = NameplateReviewLogic.decide(missingSerial, "SN-778812", confirmed = true, now)!!
        assertEquals(ReviewDecision.ENTERED, r.decision)
        assertNull(r.extractedValue)
        assertEquals(FieldStatus.NOT_FOUND, r.extractedStatus)
    }

    @Test fun emptyMissingFieldRecordsNothing() {
        assertNull(NameplateReviewLogic.decide(missingSerial, "", confirmed = true, now))
    }

    @Test fun resolvingAConflictIsACorrectionWithTheCandidatesUnit() {
        val r = NameplateReviewLogic.decide(conflict, "1470", confirmed = true, now)!!
        assertEquals(ReviewDecision.CORRECTED, r.decision)
        assertEquals("rpm", r.unit)
        assertEquals(FieldStatus.CONFLICT, r.extractedStatus)
    }

    @Test fun previousReviewValueIsShownInsteadOfOcr() {
        val prev = ReviewedField(NameplateField.VOLTAGE, ReviewDecision.CORRECTED, "400", "V", "415", FieldStatus.EXTRACTED, reviewedAt = now)
        assertEquals("400", NameplateReviewLogic.initialText(voltage, prev))
        assertEquals("415", NameplateReviewLogic.initialText(voltage, null))
        assertEquals("", NameplateReviewLogic.initialText(missingSerial, null))
    }

    @Test fun reviewedFieldSerialisesWithWireNames() {
        val json = Gson().toJson(NameplateReviewLogic.decide(voltage, "400", true, now))
        assertTrue(json, json.contains("\"field\":\"voltage\""))
        assertTrue(json, json.contains("\"decision\":\"corrected\""))
        assertTrue(json, json.contains("\"source\":\"user\""))
    }
}
