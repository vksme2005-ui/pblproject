package com.twinview.app.imaging.android

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.twinview.app.domain.model.RecognitionImageUpload
import com.twinview.app.domain.model.MachineIdentificationReply
import com.twinview.app.domain.model.RecognitionSessionInfo
import com.twinview.app.domain.repository.RecognitionRepository
import com.twinview.app.domain.result.AppResult
import com.twinview.app.imaging.core.CaptureRecord
import com.twinview.app.imaging.core.CaptureStatus
import com.twinview.app.imaging.core.FieldStatus
import com.twinview.app.imaging.core.NameplateParser
import com.twinview.app.imaging.core.NameplateReading
import com.twinview.app.imaging.core.NameplateReview
import com.twinview.app.imaging.core.OcrRunStatus
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.PipelineConfig
import com.twinview.app.imaging.core.QualityVerdict
import com.twinview.app.imaging.core.ReviewedField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/** Parses the session's OCR into nameplate fields and stores the user's review (on the device). */
class NameplateService(private val store: CaptureStore, private val parser: NameplateParser = NameplateParser()) {

    /** Re-parses every photo of the session that has OCR (nameplates, and components read on request). */
    suspend fun reading(sessionId: String): NameplateReading = withContext(Dispatchers.IO) {
        val captures = store.listCaptures(sessionId).filter { it.ocr?.status == OcrRunStatus.DONE }
        val results = captures.mapNotNull { store.readOcr(sessionId, it.id) }
        val lowQuality = captures.filter { it.assessment?.verdict == QualityVerdict.RETAKE }.map { it.id }.toSet()
        parser.parse(results, lowQuality)
    }

    suspend fun review(sessionId: String): NameplateReview? = withContext(Dispatchers.IO) { store.readReview(sessionId) }

    suspend fun saveReview(sessionId: String, fields: List<ReviewedField>): NameplateReview = withContext(Dispatchers.IO) {
        NameplateReview(parserVersion = NameplateParser.VERSION, fields = fields, updatedAt = Instant.now().toString())
            .also { store.writeReview(sessionId, it) }
    }

    fun hasOcr(captures: List<CaptureRecord>) = captures.any { it.ocr?.status == OcrRunStatus.DONE }
}

/**
 * Uploads a device session to Supabase (Milestone 3): session row -> each photo (original +
 * processed + metadata + OCR) -> parsed nameplate + review. Never creates or changes an asset.
 * Safe to retry: the session and photos already on the server are reused, not duplicated.
 */
class RecognitionSync(
    private val store: CaptureStore,
    private val repo: RecognitionRepository,
    private val nameplates: NameplateService,
    private val config: PipelineConfig,
    private val gson: Gson,
) {
    suspend fun sync(sessionId: String): AppResult<RecognitionSessionInfo> = withContext(Dispatchers.IO) {
        Log.i(TAG, "stage=capture_load status=started")
        val captures = store.listCaptures(sessionId)
        if (captures.isEmpty()) {
            Log.w(TAG, "stage=capture_load status=failed reason=no_captures")
            return@withContext AppResult.Failure(com.twinview.app.domain.result.AppError.NotFound)
        }
        Log.i(TAG, "stage=capture_load status=complete count=${captures.size}")
        val quality = qualitySummary(captures)
        val engine = if (captures.any { it.ocr?.status == OcrRunStatus.DONE }) MlKitOcrEngine.ENGINE_LABEL else null

        Log.i(TAG, "stage=recognition_session_sync status=started")
        val session = repo.ensureSession(sessionId, config.version, engine, quality)
        if (session !is AppResult.Success) {
            Log.w(TAG, "stage=recognition_session_sync status=failed error=${(session as AppResult.Failure).error::class.simpleName}")
            return@withContext session
        }
        Log.i(TAG, "stage=recognition_session_sync status=complete")
        val serverId = session.data.id
        store.writeServerSessionId(sessionId, serverId)

        Log.i(TAG, "stage=recognition_image_sync status=started count=${captures.size}")
        for (c in captures) {
            val upload = toUpload(sessionId, c)
            val r = repo.uploadImage(serverId, upload)
            if (r is AppResult.Failure) {
                Log.w(TAG, "stage=recognition_image_sync status=failed error=${r.error::class.simpleName}")
                return@withContext r
            }
        }
        Log.i(TAG, "stage=recognition_image_sync status=complete")

        Log.i(TAG, "stage=ocr_context_prepare status=started")
        val ocr = JsonObject().apply {
            add("reading", gson.toJsonTree(nameplates.reading(sessionId)))
            nameplates.review(sessionId)?.let { add("review", gson.toJsonTree(it)) }
        }
        Log.i(TAG, "stage=ocr_context_prepare status=complete")
        repo.saveOcrResults(serverId, ocr.toString(), quality, engine)
    }

    /** Uploads/reuses the photos and OCR, then asks the authenticated Edge Function to identify them. */
    suspend fun identify(sessionId: String): AppResult<MachineIdentificationReply> = withContext(Dispatchers.IO) {
        Log.i(TAG, "flow=identify_machine status=started")
        when (val uploaded = sync(sessionId)) {
            is AppResult.Success -> {
                Log.i(TAG, "stage=sync_before_edge_function status=complete")
                repo.identifyMachine(uploaded.data.id)
            }
            is AppResult.Failure -> {
                Log.w(TAG, "stage=sync_before_edge_function status=failed error=${uploaded.error::class.simpleName}")
                uploaded
            }
        }
    }

    private companion object { const val TAG = "TwinViewRecognition" }

    private fun qualitySummary(captures: List<CaptureRecord>): String = JsonObject().apply {
        addProperty("photos", captures.size)
        addProperty("good", captures.count { it.assessment?.verdict == QualityVerdict.GOOD })
        addProperty("usable", captures.count { it.assessment?.verdict == QualityVerdict.USABLE })
        addProperty("retake", captures.count { it.assessment?.verdict == QualityVerdict.RETAKE })
        addProperty("processing_failed", captures.count { it.status == CaptureStatus.PROCESSING_FAILED })
        addProperty("nameplates", captures.count { it.kind == PhotoKind.NAMEPLATE })
        addProperty("pipeline_version", config.version)
    }.toString()

    private fun toUpload(sessionId: String, c: CaptureRecord): RecognitionImageUpload {
        val originalFile = store.originalFile(sessionId, c)
        val processedFile: File? = store.processedFile(sessionId, c)?.takeIf { it.exists() }
        val ext = c.original.fileName.substringAfterLast('.', "jpg")
        val processing = JsonObject().apply {
            addProperty("status", c.status.name.lowercase())
            add("steps", gson.toJsonTree(c.pipeline.steps))
            c.error?.let { addProperty("error", it) }
            add("training_labels", gson.toJsonTree(c.training))
        }
        return RecognitionImageUpload(
            clientCaptureId = c.id,
            kind = c.kind.wire,
            mimeType = c.original.mimeType,
            extension = ext,
            sha256 = c.original.sha256,
            width = c.original.width.takeIf { it > 0 },
            height = c.original.height.takeIf { it > 0 },
            originalBytes = { originalFile.readBytes() },
            processedJpeg = processedFile?.let { f -> { f.readBytes() } },
            processedWidth = c.processed?.width,
            processedHeight = c.processed?.height,
            qualityVerdict = c.assessment?.verdict?.name?.lowercase(),
            qualityMetricsJson = gson.toJson(c.metrics ?: JsonObject()),
            processingJson = processing.toString(),
            pipelineVersion = c.pipeline.version,
            pipelineFingerprint = c.pipeline.fingerprint,
            ocrJson = store.readOcr(sessionId, c.id)?.let { gson.toJson(it) },
            capturedAt = c.createdAt,
        )
    }
}

/** True when a reading has at least one field the user could review. */
fun NameplateReading.hasAnyValue(): Boolean = fields.any { it.status != FieldStatus.NOT_FOUND }
