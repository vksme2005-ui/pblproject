package com.twinview.app.data.repository

import com.twinview.app.core.config.AppConfig
import com.twinview.app.core.config.Buckets
import com.twinview.app.core.logging.Logger
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.api.StorageApi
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
        val paths = listImages(id).getOrNull().orEmpty().map { it.storagePath }
        val result = caller.callUnit(ApiSource.REST) { rest.deleteAsset(eq(id)) }
        if (result is AppResult.Success && paths.isNotEmpty()) {
            caller.call(ApiSource.STORAGE) { storage.delete(Buckets.ASSET_IMAGES, PrefixesBody(paths)) }
                .let { if (it is AppResult.Failure) logger.w(TAG, "Orphaned ${paths.size} image file(s) for deleted asset") }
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
        caller.call(ApiSource.STORAGE) {
            storage.sign(Buckets.ASSET_IMAGES, encodePath(storagePath), SignUrlBody(config.signedUrlTtlSeconds))
        }.flatMap { dto ->
            dto.signedUrl?.let { AppResult.Success(config.supabaseUrl + "/storage/v1" + it) }
                ?: AppResult.Failure(AppError.Unknown("No signed URL"))
        }

    private companion object {
        const val TAG = "AssetRepository"
        val JPEG = "image/jpeg".toMediaType()
    }
}

/** Percent-encodes each segment of a storage object path. */
internal fun encodePath(path: String): String =
    path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
