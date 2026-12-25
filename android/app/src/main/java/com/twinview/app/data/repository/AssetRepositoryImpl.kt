package com.twinview.app.data.repository

import com.twinview.app.core.config.AppConfig
import com.twinview.app.core.config.Buckets
import com.twinview.app.core.logging.Logger
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.api.StorageApi
import com.twinview.app.data.remote.api.FunctionsApi
import com.twinview.app.data.remote.dto.AssetDocumentWriteDto
import com.twinview.app.data.remote.dto.AssetIntelligenceSummaryRequestDto
import com.twinview.app.data.remote.dto.AssetImageWriteDto
import com.twinview.app.data.remote.dto.PrefixesBody
import com.twinview.app.data.remote.dto.PrimaryImagePatchDto
import com.twinview.app.data.remote.dto.SignUrlBody
import com.twinview.app.data.remote.dto.StatusPatchDto
import com.twinview.app.data.remote.eq
import com.twinview.app.data.session.SessionManager
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetCategory
import com.twinview.app.domain.model.AssetImage
import com.twinview.app.domain.model.AssetInput
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.AssetDocument
import com.twinview.app.domain.model.AssetIntelligenceSummary
import com.twinview.app.domain.model.AssetTimelineEvent
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap
import com.twinview.app.domain.result.getOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

class AssetRepositoryImpl(
    private val rest: RestApi,
    private val storage: StorageApi,
    private val functions: FunctionsApi,
    private val caller: ApiCaller,
    private val sessions: SessionManager,
    private val config: AppConfig,
    private val logger: Logger,
) : AssetRepository {

    override suspend fun listAssets(): AppResult<List<Asset>> =
        caller.call(ApiSource.REST) { rest.assets(mapOf("select" to "*", "order" to "updated_at.desc")) }.many(Mappers::asset)

    override suspend fun getAsset(id: String): AppResult<Asset> =
        caller.call(ApiSource.REST) { rest.assets(mapOf("select" to "*", "id" to eq(id))) }.single(Mappers::asset)

    override suspend fun createAsset(input: AssetInput): AppResult<Asset> =
        caller.call(ApiSource.REST) { rest.insertAsset(Mappers.assetWrite(input)) }.single(Mappers::asset)

    override suspend fun updateAsset(id: String, input: AssetInput): AppResult<Asset> =
        caller.call(ApiSource.REST) { rest.updateAsset(eq(id), Mappers.assetWrite(input)) }.single(Mappers::asset)

    override suspend fun updateStatus(id: String, status: AssetStatus): AppResult<Asset> =
        caller.call(ApiSource.REST) { rest.patchAssetStatus(eq(id), StatusPatchDto(status.wire)) }.single(Mappers::asset)

    override suspend fun deleteAsset(id: String): AppResult<Unit> {
        // Collect image paths first: the rows cascade-delete with the asset, the files do not.
        val imagePaths = listImages(id).getOrNull().orEmpty().map { it.storagePath }
        val documentPaths = listDocuments(id).getOrNull().orEmpty().map { it.storagePath }
        val result = caller.callUnit(ApiSource.REST) { rest.deleteAsset(eq(id)) }
        if (result is AppResult.Success) {
            if (imagePaths.isNotEmpty()) caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_IMAGES, PrefixesBody(imagePaths)) }
                .let { if (it is AppResult.Failure) logger.w(TAG, "Orphaned ${imagePaths.size} image file(s) for deleted asset") }
            if (documentPaths.isNotEmpty()) caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_DOCUMENTS, PrefixesBody(documentPaths)) }
                .let { if (it is AppResult.Failure) logger.w(TAG, "Orphaned ${documentPaths.size} document file(s) for deleted asset") }
        }
        return result
    }

    override suspend fun listCategories(): AppResult<List<AssetCategory>> =
        caller.call(ApiSource.REST) { rest.categories() }.many(Mappers::category)

    override suspend fun listImages(assetId: String): AppResult<List<AssetImage>> =
        caller.call(ApiSource.REST) { rest.assetImages(eq(assetId)) }.many(Mappers::assetImage)

    override suspend fun addImage(assetId: String, jpeg: ByteArray, width: Int, height: Int): AppResult<AssetImage> =
        requireUser(sessions.currentUserId).flatMap { uid ->
            val path = "$uid/$assetId/${UUID.randomUUID()}.jpg"
            val body = jpeg.toRequestBody(JPEG)
            caller.call(ApiSource.STORAGE) { storage.upload(Buckets.ASSET_IMAGES, path, "false", body) }.flatMap {
                val row = caller.call(ApiSource.REST) {
                    rest.insertAssetImage(AssetImageWriteDto(assetId, path, width, height, jpeg.size.toLong()))
                }.single(Mappers::assetImage)
                if (row is AppResult.Failure) {
                    // Keep storage and table consistent: remove the file we just uploaded.
                    caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_IMAGES, PrefixesBody(listOf(path))) }
                } else {
                    setPrimaryIfMissing(assetId, path)
                }
                row
            }
        }

    private suspend fun setPrimaryIfMissing(assetId: String, path: String) {
        val asset = getAsset(assetId).getOrNull() ?: return
        if (asset.primaryImagePath == null) {
            caller.call(ApiSource.REST) { rest.patchPrimaryImage(eq(assetId), PrimaryImagePatchDto(path)) }
        }
    }

    override suspend fun deleteImage(image: AssetImage): AppResult<Unit> {
        val result = caller.callUnit(ApiSource.REST) { rest.deleteAssetImage(eq(image.id)) }
        if (result is AppResult.Failure) return result
        caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_IMAGES, PrefixesBody(listOf(image.storagePath))) }
        val asset = getAsset(image.assetId).getOrNull()
        if (asset?.primaryImagePath == image.storagePath) {
            val next = listImages(image.assetId).getOrNull()?.firstOrNull()?.storagePath
            caller.call(ApiSource.REST) { rest.patchPrimaryImage(eq(image.assetId), PrimaryImagePatchDto(next)) }
        }
        return AppResult.Success(Unit)
    }

    override suspend fun imageUrl(storagePath: String): AppResult<String> =
        signedUrl(Buckets.ASSET_IMAGES, storagePath)

    override suspend fun listDocuments(assetId: String): AppResult<List<AssetDocument>> =
        caller.call(ApiSource.REST) { rest.assetDocuments(eq(assetId)) }.many(Mappers::assetDocument)

    override suspend fun addDocument(
        assetId: String, fileName: String, mimeType: String, bytes: ByteArray,
    ): AppResult<AssetDocument> {
        if (mimeType !in DOCUMENT_MIME_TYPES || bytes.isEmpty() || bytes.size > MAX_DOCUMENT_BYTES) {
            return AppResult.Failure(AppError.Rejected("Choose a supported PDF, DOCX, XLSX, CSV or text file up to 25 MB."))
        }
        val displayName = fileName.substringAfterLast('/').substringAfterLast('\\').trim().take(240)
        if (displayName.isBlank()) return AppResult.Failure(AppError.Rejected("The document needs a file name."))
        return requireUser(sessions.currentUserId).flatMap { uid ->
            val path = "$uid/$assetId/${UUID.randomUUID()}"
            val content = bytes.toRequestBody(mimeType.toMediaType())
            caller.call(ApiSource.STORAGE) {
                storage.upload(Buckets.ASSET_DOCUMENTS, encodePath(path), "false", content)
            }.flatMap {
                val inserted = caller.call(ApiSource.REST) {
                    rest.insertAssetDocument(AssetDocumentWriteDto(assetId, displayName, mimeType, path, bytes.size.toLong()))
                }.single(Mappers::assetDocument)
                if (inserted is AppResult.Failure) {
                    caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_DOCUMENTS, PrefixesBody(listOf(path))) }
                }
                inserted
            }
        }
    }

    override suspend fun deleteDocument(document: AssetDocument): AppResult<Unit> {
        val deleted = caller.callUnit(ApiSource.REST) { rest.deleteAssetDocument(eq(document.id)) }
        if (deleted is AppResult.Success) {
            caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_DOCUMENTS, PrefixesBody(listOf(document.storagePath))) }
                .let { if (it is AppResult.Failure) logger.w(TAG, "Orphaned document file for asset ${document.assetId}") }
        }
        return deleted
    }

    override suspend fun documentUrl(storagePath: String): AppResult<String> =
        signedUrl(Buckets.ASSET_DOCUMENTS, storagePath)

    override suspend fun listTimeline(assetId: String): AppResult<List<AssetTimelineEvent>> =
        caller.call(ApiSource.REST) { rest.assetTimeline(eq(assetId)) }.many(Mappers::assetTimelineEvent)

    override suspend fun getIntelligenceSummary(assetId: String): AppResult<AssetIntelligenceSummary?> =
        caller.call(ApiSource.REST) { rest.assetIntelligenceSummaries(eq(assetId)) }.flatMap { rows ->
            if (rows.isEmpty()) AppResult.Success(null)
            else Mappers.assetIntelligenceSummary(rows.first())?.let { AppResult.Success(it) }
                ?: AppResult.Failure(AppError.Unknown("Malformed asset summary"))
        }

    override suspend fun generateIntelligenceSummary(assetId: String): AppResult<AssetIntelligenceSummary> =
        caller.call(ApiSource.FUNCTIONS) {
            functions.assetIntelligenceSummary(AssetIntelligenceSummaryRequestDto(assetId))
        }.flatMap { envelope ->
            envelope.data?.let(Mappers::assetIntelligenceSummary)?.let { AppResult.Success(it) }
                ?: AppResult.Failure(AppError.Unknown("Asset summary returned no content"))
        }

    private suspend fun signedUrl(bucket: String, storagePath: String): AppResult<String> =
        caller.call(ApiSource.STORAGE) {
            storage.sign(bucket, encodePath(storagePath), SignUrlBody(config.signedUrlTtlSeconds))
        }.flatMap { dto ->
            dto.signedUrl?.let { AppResult.Success(config.supabaseUrl + "/storage/v1" + it) }
                ?: AppResult.Failure(AppError.Unknown("No signed URL"))
        }

    private companion object {
        const val TAG = "AssetRepository"
        const val MAX_DOCUMENT_BYTES = 25 * 1024 * 1024
        val DOCUMENT_MIME_TYPES = setOf(
            "application/pdf",
            "text/plain",
            "text/csv",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        )
        val JPEG = "image/jpeg".toMediaType()
    }
}

/** Percent-encodes each segment of a storage object path. */
internal fun encodePath(path: String): String =
    path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
