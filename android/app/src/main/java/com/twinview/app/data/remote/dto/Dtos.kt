package com.twinview.app.data.remote.dto

import com.google.gson.annotations.SerializedName

// Wire-format models for Supabase REST (PostgREST), Auth (GoTrue), Storage and Edge Functions.
// Every field is nullable: Gson does not honour Kotlin null-safety, so mappers apply defaults.

// ---------- Auth ----------
data class PasswordGrantBody(val email: String, val password: String)
data class RefreshBody(@SerializedName("refresh_token") val refreshToken: String)
data class SignUpBody(val email: String, val password: String, val data: Map<String, String>)
data class EmailBody(val email: String)

data class UserDto(val id: String?, val email: String?)

data class SessionDto(
    @SerializedName("access_token") val accessToken: String?,
    @SerializedName("refresh_token") val refreshToken: String?,
    @SerializedName("expires_in") val expiresIn: Long?,
    @SerializedName("expires_at") val expiresAt: Long?,
    val user: UserDto?,
)

/** GoTrue error bodies come in two shapes depending on version. */
data class AuthErrorDto(
    val code: Any?,
    @SerializedName("error_code") val errorCode: String?,
    val msg: String?,
    val message: String?,
    val error: String?,
    @SerializedName("error_description") val errorDescription: String?,
)

// ---------- PostgREST ----------
data class PostgrestErrorDto(val code: String?, val message: String?, val details: String?, val hint: String?)

data class ProfileDto(
    val id: String?,
    @SerializedName("full_name") val fullName: String?,
    val organization: String?,
    @SerializedName("job_title") val jobTitle: String?,
    @SerializedName("preferred_ai_provider") val preferredAiProvider: String?,
)

data class ProfileWriteDto(
    @SerializedName("full_name") val fullName: String,
    val organization: String?,
    @SerializedName("job_title") val jobTitle: String?,
    @SerializedName("preferred_ai_provider") val preferredAiProvider: String?,
)

data class CategoryDto(val slug: String?, val label: String?)

data class AssetDto(
    val id: String?,
    val name: String?,
    val category: String?,
    val manufacturer: String?,
    @SerializedName("model_number") val modelNumber: String?,
    @SerializedName("serial_number") val serialNumber: String?,
    val location: String?,
    @SerializedName("installation_date") val installationDate: String?,
    val status: String?,
    val criticality: String?,
    val specifications: Map<String, Any?>?,
    val notes: String?,
    @SerializedName("primary_image_path") val primaryImagePath: String?,
    @SerializedName("created_at") val createdAt: String?,
    @SerializedName("updated_at") val updatedAt: String?,
)

/** Columns a client may write. owner_id is intentionally absent: the database sets it from auth.uid(). */
data class AssetWriteDto(
    val name: String,
    val category: String?,
    val manufacturer: String?,
    @SerializedName("model_number") val modelNumber: String?,
    @SerializedName("serial_number") val serialNumber: String,
    val location: String?,
    @SerializedName("installation_date") val installationDate: String?,
    val status: String,
    val criticality: String,
    val specifications: Map<String, String>,
    val notes: String?,
)

data class StatusPatchDto(val status: String)
data class PrimaryImagePatchDto(@SerializedName("primary_image_path") val primaryImagePath: String?)

data class AssetImageDto(
    val id: String?,
    @SerializedName("asset_id") val assetId: String?,
    @SerializedName("storage_path") val storagePath: String?,
    @SerializedName("created_at") val createdAt: String?,
)

data class AssetImageWriteDto(
    @SerializedName("asset_id") val assetId: String,
    @SerializedName("storage_path") val storagePath: String,
    val width: Int?,
    val height: Int?,
    @SerializedName("size_bytes") val sizeBytes: Long?,
)

data class AssetDocumentDto(
    val id: String?,
    @SerializedName("asset_id") val assetId: String?,
    @SerializedName("file_name") val fileName: String?,
    @SerializedName("mime_type") val mimeType: String?,
    @SerializedName("storage_path") val storagePath: String?,
    @SerializedName("size_bytes") val sizeBytes: Long?,
    @SerializedName("uploaded_at") val uploadedAt: String?,
)

data class AssetDocumentWriteDto(
    @SerializedName("asset_id") val assetId: String,
    @SerializedName("file_name") val fileName: String,
    @SerializedName("mime_type") val mimeType: String,
    @SerializedName("storage_path") val storagePath: String,
    @SerializedName("size_bytes") val sizeBytes: Long,
)

data class AssetTimelineEventDto(
    val id: String?,
    @SerializedName("event_type") val eventType: String?,
    val title: String?,
    val detail: String?,
    @SerializedName("source_id") val sourceId: String?,
    @SerializedName("event_at") val eventAt: String?,
)

data class AssetIntelligenceSummaryDto(
    @SerializedName("asset_id") val assetId: String?,
    val summary: String?,
    val provider: String?,
    val model: String?,
    @SerializedName("generated_at") val generatedAt: String?,
)

data class AssetIntelligenceSummaryRequestDto(@SerializedName("asset_id") val assetId: String)
data class AssetIntelligenceSummaryResponseDto(
    @SerializedName("asset_id") val assetId: String?,
    val summary: String?,
    val provider: String?,
    val model: String?,
    @SerializedName("generated_at") val generatedAt: String?,
)

data class NameRefDto(val name: String?)

data class ChecklistItemDto(val item: String?, val ok: Boolean?, val note: String?)

data class InspectionDto(
    val id: String?,
    @SerializedName("asset_id") val assetId: String?,
    @SerializedName("inspected_at") val inspectedAt: String?,
    @SerializedName("inspector_name") val inspectorName: String?,
    val status: String?,
    val condition: String?,
    val checklist: List<ChecklistItemDto>?,
    val notes: String?,
    @SerializedName("ai_summary") val aiSummary: String?,
    @SerializedName("ai_provider") val aiProvider: String?,
    @SerializedName("ai_model") val aiModel: String?,
    val assets: NameRefDto?,
)

data class InspectionWriteDto(
    @SerializedName("asset_id") val assetId: String,
    @SerializedName("inspected_at") val inspectedAt: String,
    @SerializedName("inspector_name") val inspectorName: String?,
    val status: String,
    val condition: String,
    val checklist: List<ChecklistItemDto>,
    val notes: String?,
)

data class MaintenanceDto(
    val id: String?,
    @SerializedName("asset_id") val assetId: String?,
    @SerializedName("inspection_id") val inspectionId: String?,
    @SerializedName("maintenance_type") val maintenanceType: String?,
    val status: String?,
    val title: String?,
    val description: String?,
    val technician: String?,
    @SerializedName("performed_on") val performedOn: String?,
    @SerializedName("next_due_on") val nextDueOn: String?,
    val cost: Double?,
    @SerializedName("downtime_minutes") val downtimeMinutes: Int?,
    @SerializedName("created_at") val createdAt: String?,
    val assets: NameRefDto?,
)

data class MaintenanceWriteDto(
    @SerializedName("asset_id") val assetId: String,
    @SerializedName("inspection_id") val inspectionId: String?,
    @SerializedName("maintenance_type") val maintenanceType: String,
    val status: String,
    val title: String,
    val description: String?,
    val technician: String?,
    @SerializedName("performed_on") val performedOn: String?,
    @SerializedName("next_due_on") val nextDueOn: String?,
    val cost: String?,
    @SerializedName("downtime_minutes") val downtimeMinutes: Int?,
)

data class ConversationDto(
    val id: String?,
    @SerializedName("asset_id") val assetId: String?,
    val title: String?,
    @SerializedName("updated_at") val updatedAt: String?,
)

data class MessageDto(
    val id: String?,
    val role: String?,
    val content: String?,
    val provider: String?,
    val model: String?,
    @SerializedName("created_at") val createdAt: String?,
)

data class ReportDto(
    val id: String?,
    @SerializedName("report_type") val reportType: String?,
    val title: String?,
    val status: String?,
    @SerializedName("storage_path") val storagePath: String?,
    @SerializedName("row_count") val rowCount: Int?,
    val summary: Map<String, Any?>?,
    @SerializedName("error_message") val errorMessage: String?,
    @SerializedName("created_at") val createdAt: String?,
)

// ---------- Storage ----------
data class SignUrlBody(val expiresIn: Int)
data class SignedUrlDto(@SerializedName("signedURL") val signedUrl: String?)
data class PrefixesBody(val prefixes: List<String>)

// ---------- Edge Functions ----------
data class EnvelopeDto<T>(val data: T?, val error: FunctionErrorDto?)
data class FunctionErrorDto(val code: String?, val message: String?)
data class FunctionErrorEnvelopeDto(val error: FunctionErrorDto?)

data class ChatRequestDto(
    val message: String,
    @SerializedName("conversation_id") val conversationId: String?,
    @SerializedName("asset_id") val assetId: String?,
    val provider: String?,
)

data class ChatResponseDto(
    @SerializedName("conversation_id") val conversationId: String?,
    @SerializedName("user_message") val userMessage: MessageDto?,
    @SerializedName("assistant_message") val assistantMessage: MessageDto?,
    val usage: ChatUsageDto?,
)

data class ChatUsageDto(val provider: String?, val model: String?)

data class ProviderInfoDto(val id: String?, val model: String?)
data class ProvidersDto(
    @SerializedName("default_provider") val defaultProvider: String?,
    val providers: List<ProviderInfoDto>?,
    @SerializedName("daily_limit") val dailyLimit: Int?,
)

data class InspectionSummaryRequestDto(@SerializedName("inspection_id") val inspectionId: String, val provider: String?)
data class InspectionSummaryDto(val summary: String?, val provider: String?, val model: String?)

data class ReportRequestDto(
    @SerializedName("report_type") val reportType: String,
    val title: String?,
    val from: String?,
    val to: String?,
    @SerializedName("asset_id") val assetId: String?,
)

data class MachineRecognitionRequestDto(
    val action: String,
    @SerializedName("session_id") val sessionId: String,
    val asset: AssetWriteDto? = null,
)

data class MachineRecognitionDataDto(
    @SerializedName("session_id") val sessionId: String?,
    // Use JsonElement so both JSON null and an unexpected JSON shape can be handled by the mapper.
    val result: com.google.gson.JsonElement?,
    val cached: Boolean?,
    val asset: AssetDto?,
    val created: Boolean?,
)

// ---------- Machine recognition (proposed migration 20261209001100) ----------
data class RecognitionSessionDto(
    val id: String?,
    @SerializedName("client_session_id") val clientSessionId: String?,
    val status: String?,
    @SerializedName("ocr_results") val ocrResults: com.google.gson.JsonElement?,
    @SerializedName("quality_summary") val qualitySummary: com.google.gson.JsonElement?,
    @SerializedName("recognition_result") val recognitionResult: com.google.gson.JsonElement?,
    @SerializedName("recognition_error") val recognitionError: String?,
    @SerializedName("candidate_matches") val candidateMatches: com.google.gson.JsonElement?,
    @SerializedName("confirmed_asset_id") val confirmedAssetId: String?,
    @SerializedName("recognition_engine") val recognitionEngine: String?,
    @SerializedName("pipeline_version") val pipelineVersion: String?,
    @SerializedName("created_at") val createdAt: String?,
    @SerializedName("updated_at") val updatedAt: String?,
)

data class RecognitionSessionInsertDto(
    @SerializedName("client_session_id") val clientSessionId: String,
    @SerializedName("pipeline_version") val pipelineVersion: String,
    @SerializedName("recognition_engine") val recognitionEngine: String?,
    @SerializedName("quality_summary") val qualitySummary: com.google.gson.JsonObject,
)

/** OCR results + status update. Only these columns are sent (no nulls overwrite other columns). */
data class RecognitionSessionOcrPatchDto(
    @SerializedName("ocr_results") val ocrResults: com.google.gson.JsonObject,
    @SerializedName("quality_summary") val qualitySummary: com.google.gson.JsonObject,
    @SerializedName("recognition_engine") val recognitionEngine: String?,
)

data class RecognitionImageDto(
    val id: String?,
    @SerializedName("session_id") val sessionId: String?,
    @SerializedName("client_capture_id") val clientCaptureId: String?,
    val kind: String?,
    @SerializedName("original_path") val originalPath: String?,
    @SerializedName("processed_path") val processedPath: String?,
    val sha256: String?,
    @SerializedName("mime_type") val mimeType: String?,
    val width: Int?,
    val height: Int?,
    @SerializedName("size_bytes") val sizeBytes: Long?,
    @SerializedName("quality_verdict") val qualityVerdict: String?,
    @SerializedName("pipeline_version") val pipelineVersion: String?,
    @SerializedName("created_at") val createdAt: String?,
)

data class RecognitionImageInsertDto(
    @SerializedName("session_id") val sessionId: String,
    @SerializedName("client_capture_id") val clientCaptureId: String,
    val kind: String,
    @SerializedName("original_path") val originalPath: String,
    @SerializedName("processed_path") val processedPath: String?,
    val sha256: String,
    @SerializedName("mime_type") val mimeType: String,
    val width: Int?,
    val height: Int?,
    @SerializedName("size_bytes") val sizeBytes: Long,
    @SerializedName("processed_width") val processedWidth: Int?,
    @SerializedName("processed_height") val processedHeight: Int?,
    @SerializedName("quality_verdict") val qualityVerdict: String?,
    @SerializedName("quality_metrics") val qualityMetrics: com.google.gson.JsonObject,
    val processing: com.google.gson.JsonObject,
    @SerializedName("pipeline_version") val pipelineVersion: String,
    @SerializedName("pipeline_fingerprint") val pipelineFingerprint: String?,
    val ocr: com.google.gson.JsonObject?,
    @SerializedName("captured_at") val capturedAt: String?,
)
