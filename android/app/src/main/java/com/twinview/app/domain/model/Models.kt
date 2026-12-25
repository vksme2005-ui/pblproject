package com.twinview.app.domain.model

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

/** Enums carry the exact wire value used by the PostgreSQL enum types. */
interface WireEnum { val wire: String }

inline fun <reified E> wireOf(value: String?, fallback: E): E where E : Enum<E>, E : WireEnum =
    enumValues<E>().firstOrNull { it.wire == value } ?: fallback

enum class AssetStatus(override val wire: String) : WireEnum {
    ACTIVE("active"), INACTIVE("inactive"), UNDER_MAINTENANCE("under_maintenance"),
    FAULTY("faulty"), DECOMMISSIONED("decommissioned");

    val needsAttention: Boolean get() = this == FAULTY || this == UNDER_MAINTENANCE

    companion object { fun from(v: String?) = wireOf(v, ACTIVE) }
}

enum class Criticality(override val wire: String) : WireEnum {
    LOW("low"), MEDIUM("medium"), HIGH("high"), CRITICAL("critical");

    companion object { fun from(v: String?) = wireOf(v, MEDIUM) }
}

enum class InspectionCondition(override val wire: String) : WireEnum {
    GOOD("good"), FAIR("fair"), POOR("poor"), CRITICAL("critical");

    companion object { fun from(v: String?) = wireOf(v, FAIR) }
}

enum class InspectionStatus(override val wire: String) : WireEnum {
    DRAFT("draft"), COMPLETED("completed");

    companion object { fun from(v: String?) = wireOf(v, COMPLETED) }
}

enum class MaintenanceType(override val wire: String) : WireEnum {
    PREVENTIVE("preventive"), CORRECTIVE("corrective"), PREDICTIVE("predictive"),
    INSPECTION_FOLLOW_UP("inspection_follow_up"), CALIBRATION("calibration"), OTHER("other");

    companion object { fun from(v: String?) = wireOf(v, OTHER) }
}

enum class MaintenanceStatus(override val wire: String) : WireEnum {
    SCHEDULED("scheduled"), IN_PROGRESS("in_progress"), COMPLETED("completed"), CANCELLED("cancelled");

    companion object { fun from(v: String?) = wireOf(v, SCHEDULED) }
}

enum class AiProviderId(override val wire: String, val displayName: String) : WireEnum {
    GROQ("groq", "Groq"), OPENAI("openai", "OpenAI"), GEMINI("gemini", "Google Gemini"), ANTHROPIC("anthropic", "Anthropic Claude");

    companion object { fun fromOrNull(v: String?) = entries.firstOrNull { it.wire == v } }
}

enum class ReportType(override val wire: String) : WireEnum {
    ASSET_REGISTER("asset_register"), MAINTENANCE_HISTORY("maintenance_history"),
    INSPECTION_SUMMARY("inspection_summary"), AI_USAGE("ai_usage");

    companion object { fun from(v: String?) = wireOf(v, ASSET_REGISTER) }
}

enum class ReportStatus(override val wire: String) : WireEnum {
    PENDING("pending"), READY("ready"), FAILED("failed");

    companion object { fun from(v: String?) = wireOf(v, PENDING) }
}

data class User(val id: String, val email: String)

data class Profile(
    val id: String,
    val fullName: String,
    val organization: String?,
    val jobTitle: String?,
    val preferredAiProvider: AiProviderId?,
)

data class AssetCategory(val slug: String, val label: String)

data class Asset(
    val id: String,
    val name: String,
    val category: String?,
    val manufacturer: String?,
    val modelNumber: String?,
    val serialNumber: String,
    val location: String?,
    val installationDate: LocalDate?,
    val status: AssetStatus,
    val criticality: Criticality,
    val specifications: Map<String, String>,
    val notes: String?,
    val primaryImagePath: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** Validated values ready to be written (create or update). */
data class AssetInput(
    val name: String,
    val category: String?,
    val manufacturer: String?,
    val modelNumber: String?,
    val serialNumber: String,
    val location: String?,
    val installationDate: LocalDate?,
    val status: AssetStatus,
    val criticality: Criticality,
    val specifications: Map<String, String>,
    val notes: String?,
)

data class AssetImage(val id: String, val assetId: String, val storagePath: String, val createdAt: Instant)

data class AssetDocument(
    val id: String,
    val assetId: String,
    val fileName: String,
    val mimeType: String,
    val storagePath: String,
    val sizeBytes: Long,
    val uploadedAt: Instant,
)

data class AssetTimelineEvent(
    val id: String,
    val eventType: String,
    val title: String,
    val detail: String?,
    val sourceId: String?,
    val at: Instant,
)

data class AssetIntelligenceSummary(
    val assetId: String,
    val summary: String,
    val provider: AiProviderId?,
    val model: String,
    val generatedAt: Instant,
)

data class ChecklistItem(val item: String, val ok: Boolean?, val note: String? = null)

object DefaultChecklist {
    val items = listOf(
        "Guards and covers in place",
        "No abnormal noise or vibration",
        "No leaks (oil, coolant, air)",
        "Operating temperature normal",
        "Electrical cabling and connections intact",
        "Emergency stop functional",
        "Lubrication levels adequate",
        "Area clean and free of hazards",
    )
}

data class Inspection(
    val id: String,
    val assetId: String,
    val assetName: String?,
    val inspectedAt: Instant,
    val inspectorName: String?,
    val status: InspectionStatus,
    val condition: InspectionCondition,
    val checklist: List<ChecklistItem>,
    val notes: String?,
    val aiSummary: String?,
    val aiProvider: AiProviderId?,
    val aiModel: String?,
)

data class InspectionInput(
    val assetId: String,
    val inspectedAt: Instant,
    val inspectorName: String?,
    val condition: InspectionCondition,
    val checklist: List<ChecklistItem>,
    val notes: String?,
)

data class MaintenanceRecord(
    val id: String,
    val assetId: String,
    val assetName: String?,
    val inspectionId: String?,
    val type: MaintenanceType,
    val status: MaintenanceStatus,
    val title: String,
    val description: String?,
    val technician: String?,
    val performedOn: LocalDate?,
    val nextDueOn: LocalDate?,
    val cost: BigDecimal?,
    val downtimeMinutes: Int?,
    val createdAt: Instant,
)

data class MaintenanceInput(
    val assetId: String,
    /** Inspection that triggered this work, if any. */
    val inspectionId: String? = null,
    val type: MaintenanceType,
    val status: MaintenanceStatus,
    val title: String,
    val description: String?,
    val technician: String?,
    val performedOn: LocalDate?,
    val nextDueOn: LocalDate?,
    val cost: BigDecimal?,
    val downtimeMinutes: Int?,
)

data class AiConversation(val id: String, val assetId: String?, val title: String, val updatedAt: Instant)

enum class AiRole { USER, ASSISTANT }

data class AiMessage(
    val id: String,
    val role: AiRole,
    val content: String,
    val provider: AiProviderId?,
    val model: String?,
    val createdAt: Instant,
)

data class AiChatReply(
    val conversationId: String,
    val userMessage: AiMessage,
    val assistantMessage: AiMessage,
    val provider: AiProviderId?,
    val model: String?,
)

data class AiProviderInfo(val id: AiProviderId, val model: String)

data class AiProvidersConfig(val defaultProvider: AiProviderId?, val providers: List<AiProviderInfo>, val dailyLimit: Int)

data class InspectionSummaryResult(val summary: String, val provider: AiProviderId?, val model: String?)

data class Report(
    val id: String,
    val type: ReportType,
    val title: String,
    val status: ReportStatus,
    val storagePath: String?,
    val rowCount: Int?,
    val summary: Map<String, Any?>,
    val errorMessage: String?,
    val createdAt: Instant,
)

data class ReportRequest(
    val type: ReportType,
    val title: String?,
    val from: LocalDate?,
    val to: LocalDate?,
    val assetId: String?,
)

data class ActivityItem(val kind: String, val id: String, val assetName: String, val detail: String, val at: Instant)

data class DashboardSummary(
    val totalAssets: Int,
    val activeAssets: Int,
    val attentionAssets: Int,
    val inactiveAssets: Int,
    val inspections30d: Int,
    val maintenanceOverdue: Int,
    val maintenanceDue14d: Int,
    val aiRequests30d: Int,
    val statusBreakdown: Map<AssetStatus, Int>,
    val recentActivity: List<ActivityItem>,
)

// ---------- Machine recognition (Milestone 3) ----------
data class RecognitionSessionInfo(
    val id: String,
    val clientSessionId: String,
    val status: String,
    val pipelineVersion: String,
    val recognitionEngine: String?,
    /** Parsed nameplate + user review exactly as stored (JSON text). */
    val ocrResultsJson: String?,
    val recognitionResultJson: String?,
    val recognitionError: String?,
    val confirmedAssetId: String?,
    val createdAt: Instant?,
    val updatedAt: Instant?,
)

data class MachineIdentificationReply(val sessionId: String, val resultJson: String, val cached: Boolean)

data class RecognitionImageInfo(
    val id: String,
    val sessionId: String,
    val clientCaptureId: String,
    val kind: String,
    val originalPath: String,
    val processedPath: String?,
    val sha256: String,
    val qualityVerdict: String?,
    val createdAt: Instant?,
)

data class RecognitionSessionDetail(val session: RecognitionSessionInfo, val images: List<RecognitionImageInfo>)

data class RecognitionProfileImage(val kind: String, val originalUrl: String?, val processedUrl: String?)
data class RecognitionProfile(val session: RecognitionSessionInfo, val images: List<RecognitionProfileImage>)

/** Everything needed to upload one photo; bytes are read lazily from the device store. */
class RecognitionImageUpload(
    val clientCaptureId: String,
    val kind: String,
    val mimeType: String,
    val extension: String,
    val sha256: String,
    val width: Int?,
    val height: Int?,
    val originalBytes: () -> ByteArray,
    val processedJpeg: (() -> ByteArray)?,
    val processedWidth: Int?,
    val processedHeight: Int?,
    val qualityVerdict: String?,
    val qualityMetricsJson: String,
    val processingJson: String,
    val pipelineVersion: String,
    val pipelineFingerprint: String?,
    val ocrJson: String?,
    val capturedAt: String?,
)
