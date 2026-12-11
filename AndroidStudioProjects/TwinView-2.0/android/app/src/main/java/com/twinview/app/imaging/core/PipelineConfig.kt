package com.twinview.app.imaging.core

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.security.MessageDigest

/**
 * Versioned, configurable parameters for the on-device image pipeline (Milestone 1).
 *
 * The active config ships as `assets/imaging/pipeline_config.json`. Every processed capture records
 * [version] and [fingerprint] so results (and future training data) can be traced back to the exact
 * parameters that produced them. Bump [version] whenever a default or the processing code changes.
 */
data class PipelineConfig(
    val version: String = DEFAULT_VERSION,
    /** Long edge of the processed image; originals are never resized on disk. */
    val maxLongEdgePx: Int = 2048,
    /** Largest bitmap decoded from an original (protects memory on very large photos). */
    val maxDecodeLongEdgePx: Int = 4096,
    /** Quality metrics are computed at this fixed size so thresholds do not depend on camera resolution. */
    val analysisLongEdgePx: Int = 1024,
    val jpegQuality: Int = 92,
    val denoise: DenoiseParams = DenoiseParams(),
    val contrast: ContrastParams = ContrastParams(),
    val clahe: ClaheParams = ClaheParams(),
    val deskew: DeskewParams = DeskewParams(),
    val perspective: PerspectiveParams = PerspectiveParams(),
    val sharpen: SharpenParams = SharpenParams(),
    val crop: CropParams = CropParams(),
    val validation: ValidationParams = ValidationParams(),
    val quality: QualityThresholds = QualityThresholds(),
) {
    /** SHA-256 of the canonical JSON: changes whenever any parameter changes, even without a version bump. */
    fun fingerprint(): String = sha256Hex(canonicalGson.toJson(this).toByteArray(Charsets.UTF_8)).take(16)

    fun toJson(): String = prettyGson.toJson(this)

    companion object {
        const val DEFAULT_VERSION = "tv-img-1.0.0"
        private val canonicalGson: Gson = Gson()
        private val prettyGson: Gson = GsonBuilder().setPrettyPrinting().create()

        /**
         * Parses a config file. Every parameter class has defaults for all fields, so Kotlin generates
         * no-arg constructors and Gson keeps the default for any field the file leaves out.
         */
        fun fromJson(json: String): PipelineConfig {
            val parsed = canonicalGson.fromJson(json, PipelineConfig::class.java)
                ?: throw IllegalArgumentException("Empty pipeline config")
            parsed.validate()
            return parsed
        }
    }

    fun validate() {
        require(version.isNotBlank()) { "version is required" }
        require(maxLongEdgePx in 256..8192) { "maxLongEdgePx out of range" }
        require(maxDecodeLongEdgePx >= maxLongEdgePx) { "maxDecodeLongEdgePx must be >= maxLongEdgePx" }
        require(analysisLongEdgePx in 256..4096) { "analysisLongEdgePx out of range" }
        require(jpegQuality in 50..100) { "jpegQuality out of range" }
        require(clahe.clipLimit > 0 && clahe.tileGrid in 2..32) { "clahe parameters out of range" }
        require(contrast.lowPercentile in 0.0..20.0 && contrast.highPercentile in 80.0..100.0) { "contrast percentiles out of range" }
        require(deskew.maxAngleDeg in 1.0..45.0) { "deskew.maxAngleDeg out of range" }
        require(perspective.minAreaFraction in 0.01..0.95) { "perspective.minAreaFraction out of range" }
        require(validation.maxFileBytes > 0) { "validation.maxFileBytes must be positive" }
    }
}

data class DenoiseParams(
    val enabled: Boolean = true,
    /** Edge-preserving bilateral filter (fast enough on-device; keeps nameplate characters sharp). */
    val diameter: Int = 7,
    val sigmaColor: Double = 40.0,
    val sigmaSpace: Double = 40.0,
)

data class ContrastParams(
    val enabled: Boolean = true,
    /** Percentile stretch: maps [low, high] luminance percentiles onto 0..255. */
    val lowPercentile: Double = 1.0,
    val highPercentile: Double = 99.0,
    val maxGain: Double = 2.5,
    /** Gains below this are not worth applying. */
    val minGain: Double = 1.05,
)

data class ClaheParams(val enabled: Boolean = true, val clipLimit: Double = 2.0, val tileGrid: Int = 8)

data class DeskewParams(
    val enabled: Boolean = true,
    val kinds: List<PhotoKind> = listOf(PhotoKind.NAMEPLATE),
    val maxAngleDeg: Double = 20.0,
    val minAngleDeg: Double = 0.5,
    /** Hough segments shorter than this fraction of the image width are ignored. */
    val minLineFraction: Double = 0.2,
    val minLines: Int = 3,
)

data class PerspectiveParams(
    val enabled: Boolean = true,
    val kinds: List<PhotoKind> = listOf(PhotoKind.NAMEPLATE),
    /** The detected quadrilateral must cover at least this fraction of the image. */
    val minAreaFraction: Double = 0.15,
    val approxEpsilonFraction: Double = 0.02,
)

data class SharpenParams(val enabled: Boolean = true, val sigma: Double = 1.5, val amount: Double = 0.6)

data class CropParams(
    val enabled: Boolean = true,
    val kinds: List<PhotoKind> = listOf(PhotoKind.COMPONENT, PhotoKind.FULL_MACHINE),
    val marginFraction: Double = 0.03,
    /** Only crop when it removes at least this fraction of the area (avoids pointless crops). */
    val minRemovedFraction: Double = 0.10,
)

data class ValidationParams(
    /** Matches the 10 MB limit of the private Storage buckets. */
    val maxFileBytes: Long = 10L * 1024 * 1024,
    val minShortEdgePx: Int = 720,
)

/** Thresholds are applied to metrics computed at [PipelineConfig.analysisLongEdgePx]. */
data class QualityThresholds(
    /** Variance of the Laplacian: below = blurry. Nameplates need more detail than whole machines. */
    val minSharpness: Double = 60.0,
    val minSharpnessNameplate: Double = 120.0,
    /** Below this sharpness the photo is usable but flagged. */
    val warnSharpnessFactor: Double = 1.5,
    val minMeanLuma: Double = 45.0,
    val maxMeanLuma: Double = 215.0,
    val minLumaStdDev: Double = 22.0,
    /** Fraction of pixels at >= 250 (glare / blown highlights). */
    val maxHighlightClip: Double = 0.08,
    val warnHighlightClip: Double = 0.03,
    /** Fraction of pixels at <= 5 (crushed shadows). */
    val maxShadowClip: Double = 0.35,
    /** Canny edge density: nameplates without visible text/detail are flagged. */
    val minEdgeDensityNameplate: Double = 0.02,
)

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
