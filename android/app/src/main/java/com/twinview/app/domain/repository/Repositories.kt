package com.twinview.app.domain.repository

import com.twinview.app.domain.model.*
import com.twinview.app.domain.result.AppResult
import kotlinx.coroutines.flow.StateFlow

sealed interface SignUpOutcome {
    data class SignedIn(val user: User) : SignUpOutcome
    /** Email confirmation is enabled on the project; the user must confirm before signing in. */
    data class ConfirmationRequired(val email: String) : SignUpOutcome
}

interface AuthRepository {
    /** Current user, or null when signed out. Emits null when the session is revoked/expired. */
    val currentUser: StateFlow<User?>
    suspend fun signIn(email: String, password: String): AppResult<User>
    suspend fun signUp(email: String, password: String, fullName: String): AppResult<SignUpOutcome>
    suspend fun sendPasswordReset(email: String): AppResult<Unit>
    suspend fun signOut(): AppResult<Unit>
}

interface ProfileRepository {
    suspend fun getProfile(): AppResult<Profile>
    suspend fun updateProfile(fullName: String, organization: String?, jobTitle: String?, preferred: AiProviderId?): AppResult<Profile>
}

interface AssetRepository {
    suspend fun listAssets(): AppResult<List<Asset>>
    suspend fun getAsset(id: String): AppResult<Asset>
    suspend fun createAsset(input: AssetInput): AppResult<Asset>
    suspend fun updateAsset(id: String, input: AssetInput): AppResult<Asset>
    suspend fun updateStatus(id: String, status: AssetStatus): AppResult<Asset>
    suspend fun deleteAsset(id: String): AppResult<Unit>
    suspend fun listCategories(): AppResult<List<AssetCategory>>
    suspend fun listImages(assetId: String): AppResult<List<AssetImage>>
    /** Uploads a JPEG to asset-images/{uid}/{assetId}/… and records it. */
    suspend fun addImage(assetId: String, jpeg: ByteArray, width: Int, height: Int): AppResult<AssetImage>
    suspend fun deleteImage(image: AssetImage): AppResult<Unit>
    /** Short-lived signed URL for displaying a private image. */
    suspend fun imageUrl(storagePath: String): AppResult<String>
    suspend fun listDocuments(assetId: String): AppResult<List<AssetDocument>>
    /** Uploads to the private asset-documents bucket and records metadata under the caller's RLS. */
    suspend fun addDocument(assetId: String, fileName: String, mimeType: String, bytes: ByteArray): AppResult<AssetDocument>
    suspend fun deleteDocument(document: AssetDocument): AppResult<Unit>
    suspend fun documentUrl(storagePath: String): AppResult<String>
    suspend fun listTimeline(assetId: String): AppResult<List<AssetTimelineEvent>>
    suspend fun getIntelligenceSummary(assetId: String): AppResult<AssetIntelligenceSummary?>
    suspend fun generateIntelligenceSummary(assetId: String): AppResult<AssetIntelligenceSummary>
}

interface InspectionRepository {
    suspend fun listInspections(assetId: String? = null): AppResult<List<Inspection>>
    suspend fun getInspection(id: String): AppResult<Inspection>
    suspend fun createInspection(input: InspectionInput): AppResult<Inspection>
    suspend fun deleteInspection(id: String): AppResult<Unit>
    suspend fun generateAiSummary(inspectionId: String, provider: AiProviderId?): AppResult<InspectionSummaryResult>
}

interface MaintenanceRepository {
    suspend fun listRecords(assetId: String? = null): AppResult<List<MaintenanceRecord>>
    suspend fun getRecord(id: String): AppResult<MaintenanceRecord>
    suspend fun createRecord(input: MaintenanceInput): AppResult<MaintenanceRecord>
    suspend fun updateRecord(id: String, input: MaintenanceInput): AppResult<MaintenanceRecord>
    suspend fun deleteRecord(id: String): AppResult<Unit>
}

interface AiRepository {
    suspend fun providers(): AppResult<AiProvidersConfig>
    suspend fun listConversations(): AppResult<List<AiConversation>>
    suspend fun listMessages(conversationId: String): AppResult<List<AiMessage>>
    suspend fun sendMessage(conversationId: String?, assetId: String?, message: String, provider: AiProviderId?): AppResult<AiChatReply>
    suspend fun deleteConversation(id: String): AppResult<Unit>
}

interface ReportRepository {
    suspend fun dashboardSummary(): AppResult<DashboardSummary>
    suspend fun listReports(): AppResult<List<Report>>
    suspend fun generateReport(request: ReportRequest): AppResult<Report>
    suspend fun downloadUrl(report: Report): AppResult<String>
    suspend fun deleteReport(report: Report): AppResult<Unit>
}

/** Recognition sessions/photos plus the authenticated identification and confirmation endpoints. */
interface RecognitionRepository {
    /** Returns the server session for [clientSessionId], creating it if needed (idempotent). */
    suspend fun ensureSession(clientSessionId: String, pipelineVersion: String, engine: String?, qualitySummaryJson: String): AppResult<RecognitionSessionInfo>
    /** Uploads original (+ processed) photo and inserts its metadata row; skips photos already uploaded. */
    suspend fun uploadImage(sessionId: String, image: RecognitionImageUpload): AppResult<RecognitionImageInfo>
    /** Saves OCR context. Server-owned recognition state is never written by the Android client. */
    suspend fun saveOcrResults(sessionId: String, ocrResultsJson: String, qualitySummaryJson: String, engine: String?): AppResult<RecognitionSessionInfo>
    suspend fun identifyMachine(sessionId: String): AppResult<MachineIdentificationReply>
    /** Atomically creates the asset and associates it to this recognition session on the server. */
    suspend fun confirmAsset(sessionId: String, input: AssetInput): AppResult<Asset>
    suspend fun getSession(sessionId: String): AppResult<RecognitionSessionDetail>
    /** Confirmed sessions associated with the caller's asset, including short-lived image URLs. */
    suspend fun listForAsset(assetId: String): AppResult<List<RecognitionProfile>>
}
