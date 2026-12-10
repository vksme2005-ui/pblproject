package com.twinview.app.imaging.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.twinview.app.core.logging.Logger
import com.twinview.app.imaging.core.CaptureRecord
import com.twinview.app.imaging.core.CaptureSource
import com.twinview.app.imaging.core.CaptureStatus
import com.twinview.app.imaging.core.ImageValidation
import com.twinview.app.imaging.core.OcrImageVariant
import com.twinview.app.imaging.core.OcrRunInfo
import com.twinview.app.imaging.core.OcrRunStatus
import com.twinview.app.imaging.core.OriginalImageInfo
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.PipelineConfig
import com.twinview.app.imaging.core.PipelineInfo
import com.twinview.app.imaging.core.ProcessedImageInfo
import com.twinview.app.imaging.core.ProcessingStep
import com.twinview.app.imaging.core.QualityEvaluator
import com.twinview.app.imaging.core.StepStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.time.Instant
import kotlin.math.max

/** Loads the versioned pipeline config from assets, falling back to built-in defaults if it is unreadable. */
object PipelineConfigLoader {
    const val ASSET = "imaging/pipeline_config.json"

    fun load(context: Context, logger: Logger? = null): PipelineConfig = try {
        context.assets.open(ASSET).use { PipelineConfig.fromJson(it.reader().readText()) }
    } catch (e: Exception) {
        logger?.w("Imaging", "Pipeline config asset unusable (${e.message}); using built-in defaults")
        PipelineConfig()
    }
}

sealed interface IngestResult {
    /** The original was stored; [record] says whether processing succeeded and how good the photo is. */
    data class Stored(val record: CaptureRecord) : IngestResult
    /** Nothing was stored (not an image, too large, unreadable). */
    data class Rejected(val reason: String) : IngestResult
}

/**
 * Validate -> store original (untouched) -> decode with EXIF orientation -> OpenCV pipeline ->
 * store processed copy -> quality assessment -> write metadata. Every failure after the original
 * is stored keeps the original and records [CaptureStatus.PROCESSING_FAILED].
 */
class CaptureProcessor(
    private val context: Context,
    private val store: CaptureStore,
    private val config: PipelineConfig,
    private val logger: Logger,
    /** OCR engine (Milestone 2). Runs automatically only for NAMEPLATE photos. */
    private val ocrEngine: OcrEngine? = null,
) {
    private val pipeline = OpenCvPipeline(config)

    suspend fun ingest(sessionId: String, uri: Uri, kind: PhotoKind, source: CaptureSource): IngestResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val header = try {
            resolver.openInputStream(uri)?.use { readHeader(it) } ?: return@withContext IngestResult.Rejected("The photo could not be opened.")
        } catch (e: Exception) {
            return@withContext IngestResult.Rejected("The photo could not be opened (${e.javaClass.simpleName}).")
        }
        val declaredSize = querySize(uri)
        val format = when (val v = ImageValidation.validateFile(header, declaredSize, config.validation)) {
            is ImageValidation.Result.Invalid -> return@withContext IngestResult.Rejected(v.detail)
            is ImageValidation.Result.Valid -> v.format
        }

        val (captureId, dir) = store.newCaptureDir(sessionId)
        val original = try {
            val input = resolver.openInputStream(uri) ?: throw IllegalStateException("stream unavailable")
            store.writeOriginal(dir, input, format.extension, config.validation.maxFileBytes)
        } catch (e: CaptureStore.TooLargeException) {
            dir.deleteRecursively()
            return@withContext IngestResult.Rejected("The file is larger than ${e.limitBytes / (1024 * 1024)} MB.")
        } catch (e: Exception) {
            dir.deleteRecursively()
            logger.w(TAG, "Could not store original: ${e.javaClass.simpleName}", e)
            return@withContext IngestResult.Rejected("The photo could not be saved (${e.javaClass.simpleName}).")
        }

        val createdAt = Instant.now().toString()
        val decoded = try { decode(original.file) } catch (e: Throwable) { null }
        if (decoded == null) {
            val rec = CaptureRecord(
                id = captureId, sessionId = sessionId, kind = kind, source = source, createdAt = createdAt,
                status = CaptureStatus.PROCESSING_FAILED,
                original = OriginalImageInfo(original.file.name, format.mimeType, original.sizeBytes, original.sha256, 0, 0),
                pipeline = PipelineInfo(config.version, config.fingerprint(), listOf(ProcessingStep("decode", StepStatus.FAILED, detail = "image could not be decoded"))),
                error = "The image could not be decoded.",
            )
            store.writeRecord(dir, rec)
            return@withContext IngestResult.Stored(rec)
        }

        val output = withContext(Dispatchers.Default) {
            pipeline.process(decoded.bitmap, kind, decoded.originalWidth, decoded.originalHeight)
        }
        val decodeStep = ProcessingStep(
            "decode", StepStatus.APPLIED,
            mapOf("sampleSize" to decoded.sampleSize, "exifRotation" to decoded.rotationDeg, "maxDecodeLongEdgePx" to config.maxDecodeLongEdgePx),
        )
        val processedInfo = output.processed?.let { bmp ->
            try {
                val f = store.writeProcessed(dir, bmp, config.jpegQuality)
                ProcessedImageInfo(f.name, bmp.width, bmp.height, f.length())
            } catch (e: Exception) {
                logger.w(TAG, "Could not write processed image", e)
                null
            }
        }
        // OCR only where text is expected: nameplates are read automatically, using the processed
        // image (for nameplates this is the perspective-corrected crop when one was found).
        val ocrInfo = if (kind == PhotoKind.NAMEPLATE && output.processed != null && processedInfo != null) {
            runOcr(sessionId, captureId, output.processed, kind, OcrImageVariant.PROCESSED)
        } else null
        output.processed?.recycle()
        decoded.bitmap.recycle()

        val assessment = output.metrics?.let { QualityEvaluator.evaluate(it, kind, config) }
        val ok = processedInfo != null && output.metrics != null
        val rec = CaptureRecord(
            id = captureId, sessionId = sessionId, kind = kind, source = source, createdAt = createdAt,
            status = if (ok) CaptureStatus.PROCESSED else CaptureStatus.PROCESSING_FAILED,
            original = OriginalImageInfo(original.file.name, format.mimeType, original.sizeBytes, original.sha256, decoded.originalWidth, decoded.originalHeight),
            processed = processedInfo,
            metrics = output.metrics,
            assessment = assessment,
            pipeline = PipelineInfo(config.version, config.fingerprint(), listOf(decodeStep) + output.steps),
            error = if (ok) null else (output.error ?: "Processing did not complete."),
            ocr = ocrInfo,
        )
        store.writeRecord(dir, rec)
        logger.i(TAG, "capture ${rec.id} ${rec.kind.wire} ${rec.status} verdict=${assessment?.verdict}")
        IngestResult.Stored(rec)
    }

    /**
     * Reads text from an already stored photo on request (e.g. a component label). Uses the
     * processed copy when there is one, otherwise the original. Never changes either file.
     */
    suspend fun readText(record: CaptureRecord): CaptureRecord = withContext(Dispatchers.IO) {
        val processed = store.processedFile(record.sessionId, record)?.takeIf { it.exists() }
        val (file, variant) = processed?.let { it to OcrImageVariant.PROCESSED }
            ?: (store.originalFile(record.sessionId, record) to OcrImageVariant.ORIGINAL)
        val bmp = BitmapFactory.decodeFile(file.path)
        val info = if (bmp == null) {
            OcrRunInfo(OcrRunStatus.FAILED, ocrEngine?.id ?: "none", variant, error = "image could not be decoded")
        } else try {
            runOcr(record.sessionId, record.id, bmp, record.kind, variant)
        } finally {
            bmp.recycle()
        }
        record.copy(ocr = info).also { store.updateRecord(it) }
    }

    private suspend fun runOcr(sessionId: String, captureId: String, bmp: Bitmap, kind: PhotoKind, variant: OcrImageVariant): OcrRunInfo {
        val engine = ocrEngine ?: return OcrRunInfo(OcrRunStatus.FAILED, "none", variant, error = "no OCR engine")
        return try {
            val result = engine.recognize(bmp, captureId, kind, variant)
            store.writeOcr(sessionId, captureId, result)
            OcrRunInfo(OcrRunStatus.DONE, engine.id, variant, result.lines.size, result.durationMs)
        } catch (e: Exception) {
            logger.w(TAG, "OCR failed for $captureId: ${e.javaClass.simpleName}")
            OcrRunInfo(OcrRunStatus.FAILED, engine.id, variant, error = e.javaClass.simpleName + (e.message?.let { ": $it" } ?: ""))
        }
    }

    private class Decoded(val bitmap: Bitmap, val originalWidth: Int, val originalHeight: Int, val sampleSize: Int, val rotationDeg: Int)

    /** Decodes the stored original (downsampled to maxDecodeLongEdgePx) and applies its EXIF orientation. */
    private fun decode(file: File): Decoded? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= config.maxDecodeLongEdgePx) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        val rotation = try {
            when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) { 0 }
        val upright = if (rotation == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation.toFloat()) }, true).also { if (it !== bmp) bmp.recycle() }
        val swap = rotation == 90 || rotation == 270
        return Decoded(
            upright,
            if (swap) bounds.outHeight else bounds.outWidth,
            if (swap) bounds.outWidth else bounds.outHeight,
            sample, rotation,
        )
    }

    private fun readHeader(input: InputStream): ByteArray {
        val buf = ByteArray(ImageValidation.HEADER_BYTES)
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        return buf.copyOf(off)
    }

    private fun querySize(uri: Uri): Long = try {
        if (uri.scheme == "file") File(uri.path!!).length()
        else context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    } catch (_: Exception) { -1L }

    private companion object { const val TAG = "Imaging" }
}
