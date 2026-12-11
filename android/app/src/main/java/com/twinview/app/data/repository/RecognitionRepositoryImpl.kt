package com.twinview.app.data.repository

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.twinview.app.core.config.Buckets
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.api.StorageApi
import com.twinview.app.data.remote.api.FunctionsApi
import com.twinview.app.data.remote.dto.PrefixesBody
import com.twinview.app.data.remote.dto.MachineRecognitionRequestDto
import com.twinview.app.data.remote.dto.RecognitionImageDto
import com.twinview.app.data.remote.dto.RecognitionImageInsertDto
import com.twinview.app.data.remote.dto.RecognitionSessionDto
import com.twinview.app.data.remote.dto.RecognitionSessionInsertDto
import com.twinview.app.data.remote.dto.RecognitionSessionOcrPatchDto
import com.twinview.app.data.remote.eq
import com.twinview.app.data.session.SessionManager
import com.twinview.app.domain.model.RecognitionImageInfo
import com.twinview.app.domain.model.RecognitionImageUpload
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetInput
import com.twinview.app.domain.model.MachineIdentificationReply
import com.twinview.app.domain.model.RecognitionSessionDetail
import com.twinview.app.domain.model.RecognitionSessionInfo
import com.twinview.app.domain.repository.RecognitionRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap
import com.twinview.app.domain.result.getOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Supabase side of machine recognition. Paths: `<uid>/<session id>/<capture id>/original.<ext>` and
 * `.../processed.jpg` in the private `recognition-images` bucket. Uploads never overwrite (x-upsert
 * false; the bucket has no UPDATE policy) and nothing here touches the assets table.
 */
class RecognitionRepositoryImpl(
    private val rest: RestApi,
    private val storage: StorageApi,
    private val functions: FunctionsApi,
    private val caller: ApiCaller,
    private val sessions: SessionManager,
    private val gson: Gson,
) : RecognitionRepository {

    override suspend fun ensureSession(
        clientSessionId: String, pipelineVersion: String, engine: String?, qualitySummaryJson: String,
    ): AppResult<RecognitionSessionInfo> {
        val existing = caller.call(ApiSource.REST) {
            rest.recognitionSessions(mapOf("client_session_id" to eq(clientSessionId), "select" to "*"))
        }
        if (existing is AppResult.Failure) return existing
        existing.getOrNull()?.firstOrNull()?.let { dto -> toSession(dto)?.let { return AppResult.Success(it) } }
        return caller.call(ApiSource.REST) {
            rest.insertRecognitionSession(
                RecognitionSessionInsertDto(clientSessionId, pipelineVersion, engine, obj(qualitySummaryJson)),
            )
        }.single(::toSession)
    }

    override suspend fun uploadImage(sessionId: String, image: RecognitionImageUpload): AppResult<RecognitionImageInfo> =
        requireUser(sessions.currentUserId).flatMap { uid ->
            // Idempotent: a photo already recorded for this session is not uploaded again.
            val already = caller.call(ApiSource.REST) { rest.recognitionImages(eq(sessionId)) }.getOrNull()
                ?.firstOrNull { it.clientCaptureId == image.clientCaptureId }
            if (already != null) return@flatMap toImage(already)?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.NotFound)

            val folder = "$uid/$sessionId/${image.clientCaptureId}"
            val originalPath = "$folder/original.${image.extension}"
            val processedPath = if (image.processedJpeg != null) "$folder/processed.jpg" else null
            val uploaded = mutableListOf<String>()
            val originalBytes = image.originalBytes()
            val processedBytes = image.processedJpeg?.invoke()

            val original = caller.call(ApiSource.STORAGE) {
                storage.upload(Buckets.RECOGNITION_IMAGES, encodePath(originalPath), "false",
                    originalBytes.toRequestBody(image.mimeType.toMediaType()))
            }
            if (original is AppResult.Failure) return@flatMap original
            uploaded += originalPath

            if (processedPath != null && processedBytes != null) {
                val processed = caller.call(ApiSource.STORAGE) {
                    storage.upload(Buckets.RECOGNITION_IMAGES, encodePath(processedPath), "false",
                        processedBytes.toRequestBody(JPEG))
                }
                if (processed is AppResult.Failure) { cleanup(uploaded); return@flatMap processed }
                uploaded += processedPath
            }

            val row = caller.call(ApiSource.REST) {
                rest.insertRecognitionImage(
                    RecognitionImageInsertDto(
                        sessionId = sessionId, clientCaptureId = image.clientCaptureId, kind = image.kind,
                        originalPath = originalPath, processedPath = processedPath, sha256 = image.sha256,
                        mimeType = image.mimeType, width = image.width, height = image.height,
                        sizeBytes = originalBytes.size.toLong(),
                        processedWidth = processedPath?.let { image.processedWidth },
                        processedHeight = processedPath?.let { image.processedHeight },
                        qualityVerdict = image.qualityVerdict, qualityMetrics = obj(image.qualityMetricsJson),
                        processing = obj(image.processingJson), pipelineVersion = image.pipelineVersion,
                        pipelineFingerprint = image.pipelineFingerprint, ocr = image.ocrJson?.let(::obj),
                        capturedAt = image.capturedAt,
                    ),
                )
            }.single(::toImage)
            // Keep storage and table consistent: remove files whose row could not be written.
            if (row is AppResult.Failure) cleanup(uploaded)
            row
        }

    override suspend fun saveOcrResults(
        sessionId: String, ocrResultsJson: String, qualitySummaryJson: String, engine: String?,
    ): AppResult<RecognitionSessionInfo> = caller.call(ApiSource.REST) {
        rest.patchRecognitionSessionOcr(eq(sessionId), RecognitionSessionOcrPatchDto(obj(ocrResultsJson), obj(qualitySummaryJson), engine))
    }.single(::toSession)

    override suspend fun identifyMachine(sessionId: String): AppResult<MachineIdentificationReply> =
        caller.call(ApiSource.FUNCTIONS) {
            functions.machineRecognition(MachineRecognitionRequestDto("identify", sessionId))
        }.flatMap { envelope ->
            val data = envelope.data
            val id = data?.sessionId
            val result = data?.result
            if (id == null || result == null) AppResult.Failure(AppError.Unknown("Machine identification returned no result"))
            else AppResult.Success(MachineIdentificationReply(id, result.toString(), data.cached == true))
        }

    override suspend fun confirmAsset(sessionId: String, input: AssetInput): AppResult<Asset> =
        caller.call(ApiSource.FUNCTIONS) {
            functions.machineRecognition(
                MachineRecognitionRequestDto("confirm", sessionId, com.twinview.app.data.mapper.Mappers.assetWrite(input)),
            )
        }.flatMap { envelope ->
            envelope.data?.asset?.let(com.twinview.app.data.mapper.Mappers::asset)?.let { AppResult.Success(it) }
                ?: AppResult.Failure(AppError.Unknown("Asset confirmation returned no asset"))
        }

    override suspend fun getSession(sessionId: String): AppResult<RecognitionSessionDetail> {
        val session = caller.call(ApiSource.REST) { rest.recognitionSessions(mapOf("id" to eq(sessionId), "select" to "*")) }
            .single(::toSession)
        if (session is AppResult.Failure) return session
        return caller.call(ApiSource.REST) { rest.recognitionImages(eq(sessionId)) }
            .many(::toImage)
            .flatMap { imgs -> AppResult.Success(RecognitionSessionDetail((session as AppResult.Success).data, imgs)) }
    }

    private suspend fun cleanup(paths: List<String>) {
        if (paths.isNotEmpty()) caller.call(ApiSource.STORAGE) { storage.delete(Buckets.RECOGNITION_IMAGES, PrefixesBody(paths)) }
    }

    private fun obj(json: String): JsonObject = gson.fromJson(json, JsonObject::class.java) ?: JsonObject()

    private fun toSession(d: RecognitionSessionDto): RecognitionSessionInfo? {
        return RecognitionSessionInfo(
            id = d.id ?: return null,
            clientSessionId = d.clientSessionId ?: return null,
            status = d.status ?: "draft",
            pipelineVersion = d.pipelineVersion.orEmpty(),
            recognitionEngine = d.recognitionEngine,
            ocrResultsJson = d.ocrResults?.toString(),
            recognitionResultJson = d.recognitionResult?.toString(),
            recognitionError = d.recognitionError,
            confirmedAssetId = d.confirmedAssetId,
            createdAt = Mappers.instant(d.createdAt),
            updatedAt = Mappers.instant(d.updatedAt),
        )
    }

    private fun toImage(d: RecognitionImageDto): RecognitionImageInfo? {
        return RecognitionImageInfo(
        id = d.id ?: return null,
        sessionId = d.sessionId ?: return null,
        clientCaptureId = d.clientCaptureId ?: return null,
        kind = d.kind.orEmpty(),
        originalPath = d.originalPath ?: return null,
        processedPath = d.processedPath,
        sha256 = d.sha256.orEmpty(),
        qualityVerdict = d.qualityVerdict,
        createdAt = Mappers.instant(d.createdAt),
        )
    }

    private companion object { val JPEG = "image/jpeg".toMediaType() }
}
