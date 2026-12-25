package com.twinview.app.data.repository

import android.util.Log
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
import com.twinview.app.data.remote.dto.SignUrlBody
import com.twinview.app.data.remote.eq
import com.twinview.app.data.session.SessionManager
import com.twinview.app.domain.model.RecognitionImageInfo
import com.twinview.app.domain.model.RecognitionImageUpload
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetInput
import com.twinview.app.domain.model.MachineIdentificationReply
import com.twinview.app.domain.model.RecognitionSessionDetail
import com.twinview.app.domain.model.RecognitionProfile
import com.twinview.app.domain.model.RecognitionProfileImage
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
    private val config: com.twinview.app.core.config.AppConfig,
    private val gson: Gson,
) : RecognitionRepository {

    override suspend fun ensureSession(
        clientSessionId: String, pipelineVersion: String, engine: String?, qualitySummaryJson: String,
    ): AppResult<RecognitionSessionInfo> {
        Log.i(TAG, "stage=session_lookup status=started")
        val existing = caller.call(ApiSource.REST) {
            rest.recognitionSessions(mapOf("client_session_id" to eq(clientSessionId), "select" to "*"))
        }.logStage("session_lookup")
        if (existing is AppResult.Failure) return existing
        val rows = existing.getOrNull().orEmpty()
        Log.i(TAG, "stage=session_lookup status=complete rows=${rows.size}")
        rows.firstOrNull()?.let { dto ->
            val session = Mappers.recognitionSession(dto)
            if (session != null) {
                Log.i(TAG, "stage=session_reuse status=complete")
                return AppResult.Success(session)
            }
            Log.w(TAG, "stage=session_lookup status=failed reason=incomplete_session_row")
            return AppResult.Failure(AppError.Unknown("Recognition session response was incomplete"))
        }
        Log.i(TAG, "stage=session_create status=started")
        return caller.call(ApiSource.REST) {
            rest.insertRecognitionSession(
                RecognitionSessionInsertDto(clientSessionId, pipelineVersion, engine, obj(qualitySummaryJson)),
            )
        }.single { Mappers.recognitionSession(it) }.logStage("session_create")
    }

    override suspend fun uploadImage(sessionId: String, image: RecognitionImageUpload): AppResult<RecognitionImageInfo> =
        requireUser(sessions.currentUserId).flatMap { uid ->
            // Idempotent: a photo already recorded for this session is not uploaded again.
            Log.i(TAG, "stage=image_metadata_lookup status=started")
            val imageRows = caller.call(ApiSource.REST) { rest.recognitionImages(eq(sessionId)) }
                .logStage("image_metadata_lookup")
            if (imageRows is AppResult.Failure) return@flatMap imageRows
            val already = imageRows.getOrNull()
                ?.firstOrNull { it.clientCaptureId == image.clientCaptureId }
            if (already != null) {
                Log.i(TAG, "stage=image_reuse status=complete")
                return@flatMap toImage(already)?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.NotFound)
            }

            val folder = "$uid/$sessionId/${image.clientCaptureId}"
            val originalPath = "$folder/original.${image.extension}"
            val processedPath = if (image.processedJpeg != null) "$folder/processed.jpg" else null
            val uploaded = mutableListOf<String>()
            val originalBytes = image.originalBytes()
            val processedBytes = image.processedJpeg?.invoke()

            Log.i(TAG, "stage=original_image_upload status=started")
            val original = caller.call(ApiSource.STORAGE) {
                storage.upload(Buckets.RECOGNITION_IMAGES, encodePath(originalPath), "false",
                    originalBytes.toRequestBody(image.mimeType.toMediaType()))
            }.logStage("original_image_upload")
            if (original is AppResult.Failure) return@flatMap original
            uploaded += originalPath

            if (processedPath != null && processedBytes != null) {
                Log.i(TAG, "stage=processed_image_upload status=started")
                val processed = caller.call(ApiSource.STORAGE) {
                    storage.upload(Buckets.RECOGNITION_IMAGES, encodePath(processedPath), "false",
                        processedBytes.toRequestBody(JPEG))
                }.logStage("processed_image_upload")
                if (processed is AppResult.Failure) { cleanup(uploaded); return@flatMap processed }
                uploaded += processedPath
            }

            Log.i(TAG, "stage=image_metadata_insert status=started")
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
            }.single(::toImage).logStage("image_metadata_insert")
            // Keep storage and table consistent: remove files whose row could not be written.
            if (row is AppResult.Failure) cleanup(uploaded)
            row
        }

    override suspend fun saveOcrResults(
        sessionId: String, ocrResultsJson: String, qualitySummaryJson: String, engine: String?,
    ): AppResult<RecognitionSessionInfo> {
        Log.i(TAG, "stage=ocr_context_save status=started")
        return caller.call(ApiSource.REST) {
            rest.patchRecognitionSessionOcr(eq(sessionId), RecognitionSessionOcrPatchDto(obj(ocrResultsJson), obj(qualitySummaryJson), engine))
        }.single { Mappers.recognitionSession(it) }.logStage("ocr_context_save")
    }

    override suspend fun identifyMachine(sessionId: String): AppResult<MachineIdentificationReply> {
        Log.i(TAG, "stage=machine_recognition_function_request status=started")
        val response = caller.call(ApiSource.FUNCTIONS) {
            functions.machineRecognition(MachineRecognitionRequestDto("identify", sessionId))
        }
            .logStage("machine_recognition_function_request")
        if (response is AppResult.Failure) return response
        val reply = Mappers.machineIdentificationReply((response as AppResult.Success).data.data)
        if (reply == null) {
            Log.w(TAG, "stage=machine_recognition_response status=failed reason=incomplete_payload")
            return AppResult.Failure(AppError.Unknown("Machine recognition response was incomplete"))
        }
        Log.i(TAG, "stage=machine_recognition_response status=complete cached=${reply.cached}")
        return AppResult.Success(reply)
    }

    override suspend fun confirmAsset(sessionId: String, input: AssetInput): AppResult<Asset> {
        Log.i(TAG, "stage=asset_confirmation_request status=started")
        val response = caller.call(ApiSource.FUNCTIONS) {
            functions.machineRecognition(
                MachineRecognitionRequestDto("confirm", sessionId, com.twinview.app.data.mapper.Mappers.assetWrite(input)),
            )
        }
            .logStage("asset_confirmation_request")
        if (response is AppResult.Failure) return response
        val asset = (response as AppResult.Success).data.data?.asset
            ?.let(com.twinview.app.data.mapper.Mappers::asset)
            ?: return AppResult.Failure(AppError.Unknown("Asset confirmation returned no asset"))
        Log.i(TAG, "stage=asset_confirmation_response status=complete")
        return AppResult.Success(asset)
    }

    override suspend fun getSession(sessionId: String): AppResult<RecognitionSessionDetail> {
        val session = caller.call(ApiSource.REST) { rest.recognitionSessions(mapOf("id" to eq(sessionId), "select" to "*")) }
            .single { Mappers.recognitionSession(it) }
        if (session is AppResult.Failure) return session
        return caller.call(ApiSource.REST) { rest.recognitionImages(eq(sessionId)) }
            .many(::toImage)
            .flatMap { imgs -> AppResult.Success(RecognitionSessionDetail((session as AppResult.Success).data, imgs)) }
    }

    override suspend fun listForAsset(assetId: String): AppResult<List<RecognitionProfile>> {
        val sessionRows = caller.call(ApiSource.REST) {
            rest.recognitionSessions(
                mapOf(
                    "confirmed_asset_id" to eq(assetId),
                    "select" to "*",
                    "order" to "confirmed_at.desc.nullslast,created_at.desc",
                    "limit" to "20",
                ),
            )
        }.many { Mappers.recognitionSession(it) }
        if (sessionRows is AppResult.Failure) return sessionRows
        val profiles = mutableListOf<RecognitionProfile>()
        for (session in (sessionRows as AppResult.Success).data) {
            val photos = caller.call(ApiSource.REST) { rest.recognitionImages(eq(session.id)) }.many(::toImage)
            if (photos is AppResult.Failure) return photos
            val previews = (photos as AppResult.Success).data.map { photo ->
                RecognitionProfileImage(
                    kind = photo.kind,
                    originalUrl = signedUrl(photo.originalPath).getOrNull(),
                    processedUrl = photo.processedPath?.let { signedUrl(it).getOrNull() },
                )
            }
            profiles += RecognitionProfile(session, previews)
        }
        return AppResult.Success(profiles)
    }

    private suspend fun signedUrl(path: String): AppResult<String> =
        caller.call(ApiSource.STORAGE) {
            storage.sign(Buckets.RECOGNITION_IMAGES, encodePath(path), SignUrlBody(config.signedUrlTtlSeconds))
        }.flatMap { dto ->
            dto.signedUrl?.let { AppResult.Success(config.supabaseUrl + "/storage/v1" + it) }
                ?: AppResult.Failure(AppError.Unknown("No signed recognition image URL"))
        }

    private suspend fun cleanup(paths: List<String>) {
        if (paths.isNotEmpty()) caller.call(ApiSource.STORAGE) { storage.delete(Buckets.RECOGNITION_IMAGES, PrefixesBody(paths)) }
    }

    private fun obj(json: String): JsonObject = gson.fromJson(json, JsonObject::class.java) ?: JsonObject()

    private fun <T> AppResult<T>.logStage(stage: String): AppResult<T> {
        when (this) {
            is AppResult.Success -> Log.i(TAG, "stage=$stage status=complete")
            is AppResult.Failure -> Log.w(TAG, "stage=$stage status=failed error=${error::class.simpleName}")
        }
        return this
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

    private companion object {
        const val TAG = "TwinViewRecognition"
        val JPEG = "image/jpeg".toMediaType()
    }
}
