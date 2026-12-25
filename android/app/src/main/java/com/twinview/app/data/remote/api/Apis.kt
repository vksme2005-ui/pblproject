package com.twinview.app.data.remote.api

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.twinview.app.data.remote.dto.*
import okhttp3.RequestBody
import retrofit2.Call
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.QueryMap

/** Supabase Auth (GoTrue). Called with the anon key; never through the token authenticator. */
interface AuthApi {
    @POST("auth/v1/token")
    suspend fun signIn(@Query("grant_type") grantType: String, @Body body: PasswordGrantBody): Response<SessionDto>

    /** Synchronous: used from the OkHttp authenticator/interceptor threads. */
    @POST("auth/v1/token")
    fun refresh(@Query("grant_type") grantType: String, @Body body: RefreshBody): Call<SessionDto>

    @POST("auth/v1/signup")
    suspend fun signUp(@Body body: SignUpBody): Response<JsonObject>

    @POST("auth/v1/recover")
    suspend fun recover(@Body body: EmailBody): Response<Unit>

    @POST("auth/v1/logout")
    suspend fun logout(@Header("Authorization") bearer: String): Response<Unit>
}

private const val RETURN_REPRESENTATION = "Prefer: return=representation"

/** PostgREST. Every request carries the user's JWT, so Row Level Security scopes all rows. */
interface RestApi {
    // profiles
    @GET("rest/v1/profiles")
    suspend fun profiles(@Query("select") select: String = "*"): Response<List<ProfileDto>>

    @Headers(RETURN_REPRESENTATION)
    @PATCH("rest/v1/profiles")
    suspend fun updateProfile(@Query("id") idEq: String, @Body body: ProfileWriteDto): Response<List<ProfileDto>>

    // categories
    @GET("rest/v1/asset_categories")
    suspend fun categories(@Query("select") select: String = "slug,label", @Query("order") order: String = "sort_order.asc"): Response<List<CategoryDto>>

    // assets
    @GET("rest/v1/assets")
    suspend fun assets(@QueryMap query: Map<String, String>): Response<List<AssetDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/assets")
    suspend fun insertAsset(@Body body: AssetWriteDto): Response<List<AssetDto>>

    @Headers(RETURN_REPRESENTATION)
    @PATCH("rest/v1/assets")
    suspend fun updateAsset(@Query("id") idEq: String, @Body body: AssetWriteDto): Response<List<AssetDto>>

    @Headers(RETURN_REPRESENTATION)
    @PATCH("rest/v1/assets")
    suspend fun patchAssetStatus(@Query("id") idEq: String, @Body body: StatusPatchDto): Response<List<AssetDto>>

    @Headers(RETURN_REPRESENTATION)
    @PATCH("rest/v1/assets")
    suspend fun patchPrimaryImage(@Query("id") idEq: String, @Body body: PrimaryImagePatchDto): Response<List<AssetDto>>

    @DELETE("rest/v1/assets")
    suspend fun deleteAsset(@Query("id") idEq: String): Response<Unit>

    // asset images
    @GET("rest/v1/asset_images")
    suspend fun assetImages(@Query("asset_id") assetIdEq: String, @Query("order") order: String = "created_at.asc"): Response<List<AssetImageDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/asset_images")
    suspend fun insertAssetImage(@Body body: AssetImageWriteDto): Response<List<AssetImageDto>>

    @DELETE("rest/v1/asset_images")
    suspend fun deleteAssetImage(@Query("id") idEq: String): Response<Unit>

    // Asset documents (proposed profile migration); rows contain metadata only.
    @GET("rest/v1/asset_documents")
    suspend fun assetDocuments(@Query("asset_id") assetIdEq: String, @Query("order") order: String = "uploaded_at.desc"): Response<List<AssetDocumentDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/asset_documents")
    suspend fun insertAssetDocument(@Body body: AssetDocumentWriteDto): Response<List<AssetDocumentDto>>

    @DELETE("rest/v1/asset_documents")
    suspend fun deleteAssetDocument(@Query("id") idEq: String): Response<Unit>

    @GET("rest/v1/asset_timeline_events")
    suspend fun assetTimeline(@Query("asset_id") assetIdEq: String, @Query("order") order: String = "event_at.desc", @Query("limit") limit: Int = 500): Response<List<AssetTimelineEventDto>>

    @GET("rest/v1/asset_intelligence_summaries")
    suspend fun assetIntelligenceSummaries(@Query("asset_id") assetIdEq: String): Response<List<AssetIntelligenceSummaryDto>>

    // inspections
    @GET("rest/v1/inspections")
    suspend fun inspections(@QueryMap query: Map<String, String>): Response<List<InspectionDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/inspections")
    suspend fun insertInspection(@Query("select") select: String, @Body body: InspectionWriteDto): Response<List<InspectionDto>>

    @DELETE("rest/v1/inspections")
    suspend fun deleteInspection(@Query("id") idEq: String): Response<Unit>

    // maintenance
    @GET("rest/v1/maintenance_records")
    suspend fun maintenance(@QueryMap query: Map<String, String>): Response<List<MaintenanceDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/maintenance_records")
    suspend fun insertMaintenance(@Query("select") select: String, @Body body: MaintenanceWriteDto): Response<List<MaintenanceDto>>

    @Headers(RETURN_REPRESENTATION)
    @PATCH("rest/v1/maintenance_records")
    suspend fun updateMaintenance(@Query("id") idEq: String, @Query("select") select: String, @Body body: MaintenanceWriteDto): Response<List<MaintenanceDto>>

    @DELETE("rest/v1/maintenance_records")
    suspend fun deleteMaintenance(@Query("id") idEq: String): Response<Unit>

    // AI (read-only for clients; writes go through the ai-chat Edge Function)
    @GET("rest/v1/ai_conversations")
    suspend fun conversations(
        @Query("select") select: String = "id,asset_id,title,updated_at",
        @Query("order") order: String = "updated_at.desc",
        @Query("archived") archived: String = "is.false",
    ): Response<List<ConversationDto>>

    @DELETE("rest/v1/ai_conversations")
    suspend fun deleteConversation(@Query("id") idEq: String): Response<Unit>

    @GET("rest/v1/ai_messages")
    suspend fun messages(
        @Query("conversation_id") conversationIdEq: String,
        @Query("select") select: String = "id,role,content,provider,model,created_at",
        @Query("order") order: String = "created_at.asc",
    ): Response<List<MessageDto>>

    // reports
    @GET("rest/v1/reports")
    suspend fun reports(@Query("select") select: String = "*", @Query("order") order: String = "created_at.desc"): Response<List<ReportDto>>

    @DELETE("rest/v1/reports")
    suspend fun deleteReport(@Query("id") idEq: String): Response<Unit>

    // machine recognition (proposed migration 20261209001100)
    @GET("rest/v1/recognition_sessions")
    suspend fun recognitionSessions(@QueryMap query: Map<String, String>): Response<List<RecognitionSessionDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/recognition_sessions")
    suspend fun insertRecognitionSession(@Body body: RecognitionSessionInsertDto): Response<List<RecognitionSessionDto>>

    @Headers(RETURN_REPRESENTATION)
    @PATCH("rest/v1/recognition_sessions")
    suspend fun patchRecognitionSessionOcr(@Query("id") idEq: String, @Body body: RecognitionSessionOcrPatchDto): Response<List<RecognitionSessionDto>>

    @GET("rest/v1/recognition_images")
    suspend fun recognitionImages(
        @Query("session_id") sessionIdEq: String,
        @Query("select") select: String = "id,session_id,client_capture_id,kind,original_path,processed_path,sha256,mime_type,width,height,size_bytes,quality_verdict,pipeline_version,created_at",
        @Query("order") order: String = "created_at.asc",
    ): Response<List<RecognitionImageDto>>

    @Headers(RETURN_REPRESENTATION)
    @POST("rest/v1/recognition_images")
    suspend fun insertRecognitionImage(@Body body: RecognitionImageInsertDto): Response<List<RecognitionImageDto>>

    // RPC
    @POST("rest/v1/rpc/dashboard_summary")
    suspend fun dashboardSummary(@Body empty: Map<String, String> = emptyMap()): Response<JsonObject>
}

/** Supabase Storage. Paths are "{uid}/..." and enforced by storage RLS policies. */
interface StorageApi {
    @POST("storage/v1/object/{bucket}/{path}")
    suspend fun upload(
        @Path("bucket") bucket: String,
        @Path(value = "path", encoded = true) path: String,
        @Header("x-upsert") upsert: String,
        @Body body: RequestBody,
    ): Response<JsonObject>

    @POST("storage/v1/object/sign/{bucket}/{path}")
    suspend fun sign(
        @Path("bucket") bucket: String,
        @Path(value = "path", encoded = true) path: String,
        @Body body: SignUrlBody,
    ): Response<SignedUrlDto>

    @HTTP(method = "DELETE", path = "storage/v1/object/{bucket}", hasBody = true)
    suspend fun delete(@Path("bucket") bucket: String, @Body body: PrefixesBody): Response<JsonArray>
}

/** TwinView Edge Functions. AI provider keys exist only on the server side of these calls. */
interface FunctionsApi {
    @POST("functions/v1/ai-chat")
    suspend fun chat(@Body body: ChatRequestDto): Response<EnvelopeDto<ChatResponseDto>>

    @GET("functions/v1/ai-providers")
    suspend fun providers(): Response<EnvelopeDto<ProvidersDto>>

    @POST("functions/v1/inspection-summary")
    suspend fun inspectionSummary(@Body body: InspectionSummaryRequestDto): Response<EnvelopeDto<InspectionSummaryDto>>

    @POST("functions/v1/asset-intelligence-summary")
    suspend fun assetIntelligenceSummary(@Body body: AssetIntelligenceSummaryRequestDto): Response<EnvelopeDto<AssetIntelligenceSummaryResponseDto>>

    @POST("functions/v1/generate-report")
    suspend fun generateReport(@Body body: ReportRequestDto): Response<EnvelopeDto<ReportDto>>

    @POST("functions/v1/machine-recognition")
    suspend fun machineRecognition(@Body body: MachineRecognitionRequestDto): Response<EnvelopeDto<MachineRecognitionDataDto>>
}
