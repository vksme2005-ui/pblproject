package com.twinview.app.imaging.core

import com.google.gson.annotations.SerializedName

/** What the photo shows. Chosen by the user; it is also the first user-confirmed training label. */
enum class PhotoKind(val wire: String) {
    @SerializedName("full_machine") FULL_MACHINE("full_machine"),
    @SerializedName("nameplate") NAMEPLATE("nameplate"),
    @SerializedName("component") COMPONENT("component"),
}

enum class CaptureSource {
    @SerializedName("camera") CAMERA,
    @SerializedName("gallery") GALLERY,
}

enum class CaptureStatus {
    /** Original stored, processed image and metrics produced. */
    @SerializedName("processed") PROCESSED,
    /** Original stored, but decoding or OpenCV processing failed; the original is still kept. */
    @SerializedName("processing_failed") PROCESSING_FAILED,
}

enum class StepStatus {
    @SerializedName("applied") APPLIED,
    @SerializedName("skipped") SKIPPED,
    @SerializedName("failed") FAILED,
}

/** One pipeline step as it actually ran: parameters used and why it was applied or skipped. */
data class ProcessingStep(
    val name: String,
    val status: StepStatus,
    val params: Map<String, Any?> = emptyMap(),
    val detail: String? = null,
    val durationMs: Long = 0,
)

data class OriginalImageInfo(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha256: String,
    val width: Int,
    val height: Int,
)

data class ProcessedImageInfo(val fileName: String, val width: Int, val height: Int, val sizeBytes: Long)

data class PipelineInfo(val version: String, val fingerprint: String, val steps: List<ProcessingStep>)

/**
 * Labels for future custom-model training. Nothing here is guessed: every field starts empty or
 * false and is only filled from an explicit user action (e.g. confirming the asset in a later milestone).
 */
data class TrainingLabels(
    val schema: String = "twinview.capture-labels.v1",
    /** The photo kind was chosen by the user, not inferred. */
    val kindConfirmedByUser: Boolean = true,
    val confirmedAssetId: String? = null,
    val confirmedAt: String? = null,
    val labels: Map<String, String> = emptyMap(),
)

/** Sidecar metadata (`capture.json`) stored next to the original and processed files. */
data class CaptureRecord(
    val metadataVersion: Int = METADATA_VERSION,
    val id: String,
    val sessionId: String,
    val kind: PhotoKind,
    val source: CaptureSource,
    val createdAt: String,
    val status: CaptureStatus,
    val original: OriginalImageInfo,
    val processed: ProcessedImageInfo? = null,
    /** Quality of the photo as captured (measured before enhancement). */
    val metrics: QualityMetrics? = null,
    val assessment: QualityAssessment? = null,
    val pipeline: PipelineInfo,
    val error: String? = null,
    val training: TrainingLabels = TrainingLabels(),
    /** OCR run on this photo (Milestone 2); null when OCR was not run (machine photos, or not requested). */
    val ocr: OcrRunInfo? = null,
) {
    companion object { const val METADATA_VERSION = 1 }
}

/** Outcome of reading text from one photo. The text itself is in `ocr.json` next to the photo. */
data class OcrRunInfo(
    val status: OcrRunStatus,
    val engine: String,
    val imageVariant: OcrImageVariant,
    val lineCount: Int = 0,
    val durationMs: Long = 0,
    val error: String? = null,
)

enum class OcrRunStatus {
    @SerializedName("done") DONE,
    /** OCR failed; the photo and its processed copy are unaffected. */
    @SerializedName("failed") FAILED,
}
