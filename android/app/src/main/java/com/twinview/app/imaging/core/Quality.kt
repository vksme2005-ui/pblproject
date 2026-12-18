package com.twinview.app.imaging.core

import com.google.gson.annotations.SerializedName

/** Measured on the photo as captured, at [PipelineConfig.analysisLongEdgePx], before any enhancement. */
data class QualityMetrics(
    val width: Int,
    val height: Int,
    /** Variance of the Laplacian (focus / blur measure). */
    val sharpness: Double,
    val meanLuma: Double,
    val lumaStdDev: Double,
    /** Fraction of pixels at >= 250. */
    val highlightClip: Double,
    /** Fraction of pixels at <= 5. */
    val shadowClip: Double,
    /** Fraction of Canny edge pixels (detail / text presence). */
    val edgeDensity: Double,
)

enum class QualityIssue(val retakeHint: String) {
    @SerializedName("too_small") TOO_SMALL("Move closer or use a higher camera resolution."),
    @SerializedName("blurry") BLURRY("Hold the phone steady and tap to focus before taking the photo."),
    @SerializedName("slightly_blurry") SLIGHTLY_BLURRY("Slightly soft - a steadier shot would read better."),
    @SerializedName("too_dark") TOO_DARK("Add light or turn on the flash."),
    @SerializedName("too_bright") TOO_BRIGHT("The image is bright; check that important details remain visible."),
    @SerializedName("glare") GLARE("Large bright areas are clipped; check whether they obscure important details."),
    @SerializedName("some_glare") SOME_GLARE("Some bright areas are clipped; check whether important details remain visible."),
    @SerializedName("low_contrast") LOW_CONTRAST("Improve lighting so details stand out."),
    @SerializedName("crushed_shadows") CRUSHED_SHADOWS("Large areas are completely dark - add light."),
    @SerializedName("low_detail") LOW_DETAIL("No readable text found - fill the frame with the nameplate."),
}

enum class QualityVerdict {
    /** Good enough for recognition. */
    @SerializedName("good") GOOD,
    /** Usable, but a retake would likely improve results. */
    @SerializedName("usable") USABLE,
    /** Not usable for recognition: ask for another photo. */
    @SerializedName("retake") RETAKE,
}

data class QualityAssessment(
    val verdict: QualityVerdict,
    val blocking: List<QualityIssue>,
    val warnings: List<QualityIssue>,
    val thresholdsVersion: String,
) {
    val issues: List<QualityIssue> get() = blocking + warnings
}

/** Pure decision rules on top of [QualityMetrics]; no Android or OpenCV dependency so it is unit-tested on the JVM. */
object QualityEvaluator {
    fun evaluate(m: QualityMetrics, kind: PhotoKind, config: PipelineConfig): QualityAssessment {
        val t = config.quality
        val blocking = mutableListOf<QualityIssue>()
        val warnings = mutableListOf<QualityIssue>()

        // width/height are the ORIGINAL dimensions (the other metrics use the downscaled analysis copy).
        if (minOf(m.width, m.height) < config.validation.minShortEdgePx) blocking += QualityIssue.TOO_SMALL
        val minSharp = if (kind == PhotoKind.NAMEPLATE) t.minSharpnessNameplate else t.minSharpness
        when {
            m.sharpness < minSharp -> blocking += QualityIssue.BLURRY
            m.sharpness < minSharp * t.warnSharpnessFactor -> warnings += QualityIssue.SLIGHTLY_BLURRY
        }
        when {
            m.meanLuma < t.minMeanLuma -> blocking += QualityIssue.TOO_DARK
            // Bright backgrounds are common in equipment photos. Global mean luminance is a
            // warning signal, not proof that the machine or nameplate is unreadable.
            m.meanLuma > t.maxMeanLuma -> warnings += QualityIssue.TOO_BRIGHT
        }
        when {
            // This is the fraction of the whole frame at luma >= 250, not a localized glare
            // detector. A white wall or a white machine can exceed this threshold without
            // obscuring the subject, so clipping is reported as a warning for every photo kind.
            m.highlightClip > t.maxHighlightClip -> warnings += QualityIssue.GLARE
            m.highlightClip > t.warnHighlightClip -> warnings += QualityIssue.SOME_GLARE
        }
        if (m.shadowClip > t.maxShadowClip) warnings += QualityIssue.CRUSHED_SHADOWS
        if (m.lumaStdDev < t.minLumaStdDev) {
            if (kind == PhotoKind.NAMEPLATE) blocking += QualityIssue.LOW_CONTRAST else warnings += QualityIssue.LOW_CONTRAST
        }
        if (kind == PhotoKind.NAMEPLATE && m.edgeDensity < t.minEdgeDensityNameplate) blocking += QualityIssue.LOW_DETAIL

        val verdict = when {
            blocking.isNotEmpty() -> QualityVerdict.RETAKE
            warnings.isNotEmpty() -> QualityVerdict.USABLE
            else -> QualityVerdict.GOOD
        }
        return QualityAssessment(verdict, blocking, warnings, config.version)
    }
}
