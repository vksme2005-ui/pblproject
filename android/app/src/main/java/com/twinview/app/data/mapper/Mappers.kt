package com.twinview.app.data.mapper

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.twinview.app.data.remote.dto.*
import com.twinview.app.domain.model.*
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime

/** DTO ⇄ domain conversion. Pure functions; malformed rows are skipped rather than crashing the UI. */
object Mappers {

    fun instant(s: String?): Instant? = s?.let {
        runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull()
            ?: runCatching { Instant.parse(it) }.getOrNull()
    }

    fun date(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    fun user(dto: UserDto?): User? {
        val id = dto?.id ?: return null
        return User(id, dto.email.orEmpty())
    }

    fun profile(d: ProfileDto): Profile? = d.id?.let {
        Profile(it, d.fullName.orEmpty(), d.organization, d.jobTitle, AiProviderId.fromOrNull(d.preferredAiProvider))
    }

    fun category(d: CategoryDto): AssetCategory? =
        if (d.slug == null) null else AssetCategory(d.slug, d.label ?: d.slug)

    fun asset(d: AssetDto): Asset? {
        val id = d.id ?: return null
        return Asset(
            id = id,
            name = d.name.orEmpty(),
            category = d.category,
            manufacturer = d.manufacturer,
            modelNumber = d.modelNumber,
            serialNumber = d.serialNumber.orEmpty(),
            location = d.location,
            installationDate = date(d.installationDate),
            status = AssetStatus.from(d.status),
            criticality = Criticality.from(d.criticality),
            specifications = d.specifications.orEmpty().mapValues { (_, v) -> v?.let(::specValue).orEmpty() },
            notes = d.notes,
            primaryImagePath = d.primaryImagePath,
            createdAt = instant(d.createdAt) ?: Instant.EPOCH,
            updatedAt = instant(d.updatedAt) ?: Instant.EPOCH,
        )
    }

    /** Gson decodes JSON numbers as Double; render 5.0 as "5". */
    private fun specValue(v: Any): String = when (v) {
        is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        else -> v.toString()
    }

    fun assetWrite(i: AssetInput) = AssetWriteDto(
        name = i.name, category = i.category, manufacturer = i.manufacturer, modelNumber = i.modelNumber,
        serialNumber = i.serialNumber, location = i.location, installationDate = i.installationDate?.toString(),
        status = i.status.wire, criticality = i.criticality.wire, specifications = i.specifications, notes = i.notes,
    )

    fun assetImage(d: AssetImageDto): AssetImage? {
        val id = d.id ?: return null
        val asset = d.assetId ?: return null
        val path = d.storagePath ?: return null
        return AssetImage(id, asset, path, instant(d.createdAt) ?: Instant.EPOCH)
    }

    fun inspection(d: InspectionDto): Inspection? {
        val id = d.id ?: return null
        return Inspection(
            id = id,
            assetId = d.assetId.orEmpty(),
            assetName = d.assets?.name,
            inspectedAt = instant(d.inspectedAt) ?: Instant.EPOCH,
            inspectorName = d.inspectorName,
            status = InspectionStatus.from(d.status),
            condition = InspectionCondition.from(d.condition),
            checklist = d.checklist.orEmpty().mapNotNull { c -> c.item?.let { ChecklistItem(it, c.ok, c.note) } },
            notes = d.notes,
            aiSummary = d.aiSummary,
            aiProvider = AiProviderId.fromOrNull(d.aiProvider),
            aiModel = d.aiModel,
        )
    }

    fun inspectionWrite(i: InspectionInput) = InspectionWriteDto(
        assetId = i.assetId,
        inspectedAt = i.inspectedAt.toString(),
        inspectorName = i.inspectorName,
        status = InspectionStatus.COMPLETED.wire,
        condition = i.condition.wire,
        checklist = i.checklist.map { ChecklistItemDto(it.item, it.ok, it.note?.takeIf { n -> n.isNotBlank() }) },
        notes = i.notes,
    )

    fun maintenance(d: MaintenanceDto): MaintenanceRecord? {
        val id = d.id ?: return null
        return MaintenanceRecord(
            id = id,
            assetId = d.assetId.orEmpty(),
            assetName = d.assets?.name,
            inspectionId = d.inspectionId,
            type = MaintenanceType.from(d.maintenanceType),
            status = MaintenanceStatus.from(d.status),
            title = d.title.orEmpty(),
            description = d.description,
            technician = d.technician,
            performedOn = date(d.performedOn),
            nextDueOn = date(d.nextDueOn),
            cost = d.cost?.let { BigDecimal.valueOf(it) },
            downtimeMinutes = d.downtimeMinutes,
            createdAt = instant(d.createdAt) ?: Instant.EPOCH,
        )
    }

    fun maintenanceWrite(i: MaintenanceInput) = MaintenanceWriteDto(
        assetId = i.assetId, inspectionId = i.inspectionId, maintenanceType = i.type.wire, status = i.status.wire, title = i.title,
        description = i.description, technician = i.technician, performedOn = i.performedOn?.toString(),
        nextDueOn = i.nextDueOn?.toString(), cost = i.cost?.toPlainString(), downtimeMinutes = i.downtimeMinutes,
    )

    fun conversation(d: ConversationDto): AiConversation? = d.id?.let {
        AiConversation(it, d.assetId, d.title ?: "Conversation", instant(d.updatedAt) ?: Instant.EPOCH)
    }

    fun message(d: MessageDto?): AiMessage? {
        val id = d?.id ?: return null
        val role = when (d.role) {
            "user" -> AiRole.USER
            "assistant" -> AiRole.ASSISTANT
            else -> return null
        }
        return AiMessage(id, role, d.content.orEmpty(), AiProviderId.fromOrNull(d.provider), d.model,
            instant(d.createdAt) ?: Instant.EPOCH)
    }

    fun chatReply(d: ChatResponseDto): AiChatReply? {
        val conv = d.conversationId ?: return null
        val user = message(d.userMessage) ?: return null
        val assistant = message(d.assistantMessage) ?: return null
        return AiChatReply(conv, user, assistant, AiProviderId.fromOrNull(d.usage?.provider), d.usage?.model)
    }

    fun providers(d: ProvidersDto) = AiProvidersConfig(
        defaultProvider = AiProviderId.fromOrNull(d.defaultProvider),
        providers = d.providers.orEmpty().mapNotNull { p ->
            AiProviderId.fromOrNull(p.id)?.let { AiProviderInfo(it, p.model.orEmpty()) }
        },
        dailyLimit = d.dailyLimit ?: 0,
    )

    fun report(d: ReportDto): Report? = d.id?.let {
        Report(it, ReportType.from(d.reportType), d.title.orEmpty(), ReportStatus.from(d.status), d.storagePath,
            d.rowCount, d.summary.orEmpty(), d.errorMessage, instant(d.createdAt) ?: Instant.EPOCH)
    }

    fun reportRequest(r: ReportRequest) = ReportRequestDto(
        reportType = r.type.wire, title = r.title?.takeIf { it.isNotBlank() }, from = r.from?.toString(),
        to = r.to?.toString(), assetId = r.assetId,
    )

    fun dashboard(o: JsonObject): DashboardSummary {
        fun int(k: String) = o.get(k)?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
        val breakdown = o.getAsJsonObject("status_breakdown")?.entrySet().orEmpty()
            .associate { (k, v) -> AssetStatus.from(k) to v.asInt }
        val activity = o.getAsJsonArray("recent_activity")?.mapNotNull { el: JsonElement ->
            val a = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            fun s(k: String) = a.get(k)?.takeIf { !it.isJsonNull }?.asString
            ActivityItem(s("kind") ?: "", s("id") ?: "", s("asset_name") ?: "", s("detail") ?: "",
                instant(s("at")) ?: Instant.EPOCH)
        }.orEmpty()
        return DashboardSummary(
            totalAssets = int("total_assets"), activeAssets = int("active_assets"),
            attentionAssets = int("attention_assets"), inactiveAssets = int("inactive_assets"),
            inspections30d = int("inspections_30d"), maintenanceOverdue = int("maintenance_overdue"),
            maintenanceDue14d = int("maintenance_due_14d"), aiRequests30d = int("ai_requests_30d"),
            statusBreakdown = breakdown, recentActivity = activity,
        )
    }
}
