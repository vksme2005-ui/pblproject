package com.twinview.app.imaging.core

import com.google.gson.annotations.SerializedName

/** Pixel rectangle in the coordinates of the image that was given to the OCR engine. */
data class BoundingBox(val left: Int, val top: Int, val right: Int, val bottom: Int)

data class OcrElement(val text: String, val confidence: Float? = null, val box: BoundingBox? = null)

data class OcrLine(
    val text: String,
    /** Engine confidence 0..1 when the engine reports one (ML Kit v2 does for lines and elements). */
    val confidence: Float? = null,
    val box: BoundingBox? = null,
    val angle: Float? = null,
    val elements: List<OcrElement> = emptyList(),
)

data class OcrBlock(val text: String, val box: BoundingBox? = null, val lines: List<OcrLine> = emptyList())

/** Which version of the photo was read. */
enum class OcrImageVariant {
    /** Output of the OpenCV pipeline (for nameplates: the perspective-corrected crop when found). */
    @SerializedName("processed") PROCESSED,
    @SerializedName("original") ORIGINAL,
}

/**
 * Raw OCR output for ONE photo, kept separately from the parsed fields so the parse can be re-run
 * with a newer parser without re-reading the image.
 */
data class OcrResult(
    val schema: String = SCHEMA,
    val engine: String,
    val engineVersion: String,
    /** CaptureRecord.id of the photo that was read (the provenance link). */
    val sourceImageId: String,
    val sourceKind: PhotoKind,
    val imageVariant: OcrImageVariant,
    val imageWidth: Int,
    val imageHeight: Int,
    val fullText: String,
    val blocks: List<OcrBlock>,
    val durationMs: Long = 0,
    val createdAt: String,
) {
    val lines: List<OcrLine> get() = blocks.flatMap { it.lines }

    companion object { const val SCHEMA = "twinview.ocr.v1" }
}

/** Where a value came from. Only [OCR] is produced in Milestone 2; [USER] marks the user's own entries. */
enum class FieldSource {
    @SerializedName("ocr") OCR,
    @SerializedName("vision") VISION,
    @SerializedName("database") DATABASE,
    @SerializedName("ai_inference") AI_INFERENCE,
    @SerializedName("user") USER,
}

enum class FieldStatus {
    /** One clear, plausible reading. */
    @SerializedName("extracted") EXTRACTED,
    /** Read, but doubtful: low confidence, OCR-noise correction, implausible value, poor photo, etc. */
    @SerializedName("uncertain") UNCERTAIN,
    /** Different values were read for the same field; nothing is chosen automatically. */
    @SerializedName("conflict") CONFLICT,
    /** Not found on the photos. Never filled in by guessing. */
    @SerializedName("not_found") NOT_FOUND,
}

enum class FieldGroup { IDENTIFICATION, SPECIFICATION, OTHER }

enum class NameplateField(val label: String, val group: FieldGroup, val wire: String) {
    @SerializedName("manufacturer") MANUFACTURER("Manufacturer", FieldGroup.IDENTIFICATION, "manufacturer"),
    @SerializedName("brand") BRAND("Brand", FieldGroup.IDENTIFICATION, "brand"),
    @SerializedName("model_number") MODEL_NUMBER("Model / type", FieldGroup.IDENTIFICATION, "model_number"),
    @SerializedName("serial_number") SERIAL_NUMBER("Serial number", FieldGroup.IDENTIFICATION, "serial_number"),
    @SerializedName("designation") DESIGNATION("Equipment designation", FieldGroup.IDENTIFICATION, "designation"),
    @SerializedName("power_kw") POWER_KW("Rated power (kW)", FieldGroup.SPECIFICATION, "power_kw"),
    @SerializedName("power_hp") POWER_HP("Rated power (HP)", FieldGroup.SPECIFICATION, "power_hp"),
    @SerializedName("voltage") VOLTAGE("Voltage", FieldGroup.SPECIFICATION, "voltage"),
    @SerializedName("current") CURRENT("Current", FieldGroup.SPECIFICATION, "current"),
    @SerializedName("frequency") FREQUENCY("Frequency", FieldGroup.SPECIFICATION, "frequency"),
    @SerializedName("speed_rpm") SPEED_RPM("Speed", FieldGroup.SPECIFICATION, "speed_rpm"),
    @SerializedName("phases") PHASES("Phases", FieldGroup.SPECIFICATION, "phases"),
    @SerializedName("power_factor") POWER_FACTOR("Power factor", FieldGroup.SPECIFICATION, "power_factor"),
    @SerializedName("ip_rating") IP_RATING("IP rating", FieldGroup.SPECIFICATION, "ip_rating"),
    @SerializedName("insulation_class") INSULATION_CLASS("Insulation class", FieldGroup.SPECIFICATION, "insulation_class"),
    @SerializedName("efficiency_class") EFFICIENCY_CLASS("Efficiency class", FieldGroup.SPECIFICATION, "efficiency_class"),
    @SerializedName("efficiency_percent") EFFICIENCY_PERCENT("Efficiency", FieldGroup.SPECIFICATION, "efficiency_percent"),
    @SerializedName("duty") DUTY("Duty", FieldGroup.OTHER, "duty"),
    @SerializedName("frame") FRAME("Frame size", FieldGroup.OTHER, "frame"),
    @SerializedName("ambient_temp") AMBIENT_TEMP("Ambient temperature", FieldGroup.OTHER, "ambient_temp"),
    @SerializedName("weight") WEIGHT("Weight", FieldGroup.OTHER, "weight"),
    @SerializedName("year") YEAR("Year", FieldGroup.OTHER, "year"),
}

/** One reading of a field, with everything needed to trace it back to the photo. */
data class FieldCandidate(
    val value: String,
    val unit: String? = null,
    val rawText: String,
    val confidence: Float? = null,
    val sourceImageId: String,
    val box: BoundingBox? = null,
    val notes: List<String> = emptyList(),
    val occurrences: Int = 1,
)

data class ExtractedField(
    val field: NameplateField,
    val status: FieldStatus,
    /** Null for CONFLICT (nothing chosen) and NOT_FOUND. */
    val value: String? = null,
    val unit: String? = null,
    val confidence: Float? = null,
    val rawText: String? = null,
    val sourceImageId: String? = null,
    val box: BoundingBox? = null,
    val source: FieldSource = FieldSource.OCR,
    val notes: List<String> = emptyList(),
    /** Every distinct reading; for CONFLICT these are the options the user chooses from. */
    val alternatives: List<FieldCandidate> = emptyList(),
)

/** Parsed nameplate for a recognition session (all nameplate photos combined). */
data class NameplateReading(
    val schema: String = SCHEMA,
    val parserVersion: String,
    val sourceImageIds: List<String>,
    /** One entry per [NameplateField], including NOT_FOUND ones, so missing fields are explicit. */
    val fields: List<ExtractedField>,
    /** Lines that matched no field (kept for the user to see; never discarded silently). */
    val unparsedLines: List<String>,
) {
    fun field(f: NameplateField): ExtractedField = fields.first { it.field == f }

    companion object { const val SCHEMA = "twinview.nameplate.v1" }
}

/**
 * The user's review of a [NameplateReading]. Kept separate so extracted and user-confirmed values
 * are never mixed: the reading stays exactly as OCR produced it.
 */
data class ReviewedField(
    val field: NameplateField,
    val decision: ReviewDecision,
    /** The value the user accepted or entered; null when cleared. */
    val value: String?,
    val unit: String? = null,
    /** What OCR extracted, for the audit trail (null when OCR found nothing). */
    val extractedValue: String? = null,
    val extractedStatus: FieldStatus? = null,
    val source: FieldSource = FieldSource.USER,
    val reviewedAt: String,
)

enum class ReviewDecision {
    /** User confirmed the extracted value unchanged. */
    @SerializedName("confirmed") CONFIRMED,
    /** User changed the extracted value (or picked one of the conflicting readings). */
    @SerializedName("corrected") CORRECTED,
    /** User typed a value OCR did not find. */
    @SerializedName("entered") ENTERED,
    /** User marked the extracted value as wrong without replacing it. */
    @SerializedName("rejected") REJECTED,
}

data class NameplateReview(
    val schema: String = "twinview.nameplate-review.v1",
    val parserVersion: String,
    val fields: List<ReviewedField>,
    val updatedAt: String,
)
