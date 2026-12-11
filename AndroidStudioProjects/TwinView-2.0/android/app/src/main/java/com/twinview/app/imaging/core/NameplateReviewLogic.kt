package com.twinview.app.imaging.core

/**
 * Turns what the user did on the review screen into an audited [ReviewedField]. Pure, so it is
 * unit-tested on the JVM. A field the user did not confirm stays an unverified OCR value (null here).
 */
object NameplateReviewLogic {

    /**
     * @param text what is in the value box now (trimmed here)
     * @param confirmed the "Confirmed by me" box; editing a value counts as confirming it
     */
    fun decide(extracted: ExtractedField, text: String, confirmed: Boolean, now: String): ReviewedField? {
        val value = text.trim().ifEmpty { null }
        val original = extracted.value
        val edited = value != original
        if (!confirmed && !edited) return null
        val decision = when {
            value == null && original == null -> return null // nothing to confirm
            value == null -> ReviewDecision.REJECTED
            original == null && extracted.status == FieldStatus.CONFLICT -> ReviewDecision.CORRECTED // user resolved the conflict
            original == null -> ReviewDecision.ENTERED // OCR found nothing
            value == original -> ReviewDecision.CONFIRMED
            else -> ReviewDecision.CORRECTED
        }
        return ReviewedField(
            field = extracted.field,
            decision = decision,
            value = value,
            unit = extracted.unit ?: extracted.alternatives.firstOrNull()?.unit,
            extractedValue = original,
            extractedStatus = extracted.status,
            reviewedAt = now,
        )
    }

    /** Value to show in the box: the user's earlier review wins over OCR. */
    fun initialText(extracted: ExtractedField, previous: ReviewedField?): String =
        previous?.value ?: extracted.value.orEmpty()
}
