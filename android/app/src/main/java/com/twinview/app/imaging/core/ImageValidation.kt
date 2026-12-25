package com.twinview.app.imaging.core

/** File-level checks done before anything is stored: real image type (by content), size limits. */
object ImageValidation {
    enum class Format(val mimeType: String, val extension: String) {
        JPEG("image/jpeg", "jpg"),
        PNG("image/png", "png"),
        WEBP("image/webp", "webp"),
    }

    sealed interface Result {
        data class Valid(val format: Format) : Result
        data class Invalid(val reason: Reason, val detail: String) : Result
    }

    enum class Reason { EMPTY, TOO_LARGE, UNSUPPORTED_TYPE, TOO_SMALL }

    /** Identifies the format from the file's first bytes (never trusts the name or the declared MIME type). */
    fun sniff(header: ByteArray): Format? {
        fun at(i: Int) = if (i < header.size) header[i].toInt() and 0xFF else -1
        if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return Format.JPEG
        if (at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47 &&
            at(4) == 0x0D && at(5) == 0x0A && at(6) == 0x1A && at(7) == 0x0A
        ) return Format.PNG
        if (header.size >= 12 &&
            String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(header, 8, 4, Charsets.US_ASCII) == "WEBP"
        ) return Format.WEBP
        return null
    }

    /** Checks the file before it is copied: [header] is the first bytes, [sizeBytes] the total size if known (-1 if not). */
    fun validateFile(header: ByteArray, sizeBytes: Long, params: ValidationParams): Result {
        if (header.isEmpty() || sizeBytes == 0L) return Result.Invalid(Reason.EMPTY, "The file is empty.")
        if (sizeBytes > params.maxFileBytes) {
            return Result.Invalid(Reason.TOO_LARGE, "The file is larger than ${params.maxFileBytes / (1024 * 1024)} MB.")
        }
        val format = sniff(header)
            ?: return Result.Invalid(Reason.UNSUPPORTED_TYPE, "Only JPEG, PNG and WebP photos are supported.")
        return Result.Valid(format)
    }

    /** Checks decoded dimensions. */
    fun validateDimensions(width: Int, height: Int, params: ValidationParams): Result.Invalid? {
        if (width <= 0 || height <= 0) return Result.Invalid(Reason.UNSUPPORTED_TYPE, "The image could not be decoded.")
        if (minOf(width, height) < params.minShortEdgePx) {
            return Result.Invalid(
                Reason.TOO_SMALL,
                "The photo is ${width}x$height; at least ${params.minShortEdgePx}px on the short side is needed.",
            )
        }
        return null
    }

    const val HEADER_BYTES = 16
}
