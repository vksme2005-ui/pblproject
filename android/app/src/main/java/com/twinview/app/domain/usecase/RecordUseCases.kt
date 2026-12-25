package com.twinview.app.domain.usecase

import com.twinview.app.domain.model.AiChatReply
import com.twinview.app.domain.model.AiProviderId
import com.twinview.app.domain.model.ChecklistItem
import com.twinview.app.domain.model.Inspection
import com.twinview.app.domain.model.InspectionCondition
import com.twinview.app.domain.model.InspectionInput
import com.twinview.app.domain.model.MaintenanceInput
import com.twinview.app.domain.model.MaintenanceRecord
import com.twinview.app.domain.model.MaintenanceStatus
import com.twinview.app.domain.model.MaintenanceType
import com.twinview.app.domain.repository.AiRepository
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.repository.MaintenanceRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.Issue
import com.twinview.app.domain.validation.Rules
import com.twinview.app.domain.validation.Validator
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

data class MaintenanceForm(
    val assetId: String? = null,
    val inspectionId: String? = null,
    val type: MaintenanceType = MaintenanceType.PREVENTIVE,
    val status: MaintenanceStatus = MaintenanceStatus.COMPLETED,
    val title: String = "",
    val description: String = "",
    val technician: String = "",
    val performedOn: String = "",
    val nextDueOn: String = "",
    val cost: String = "",
    val downtimeMinutes: String = "",
)

class SaveMaintenanceUseCase(private val repo: MaintenanceRepository, private val clock: Clock = Clock.systemDefaultZone()) {
    fun validate(form: MaintenanceForm): Pair<MaintenanceInput?, Map<Field, Issue>> {
        val v = Validator()
        v.check(Field.ASSET, !form.assetId.isNullOrBlank(), Issue.REQUIRED)
        v.required(Field.TITLE, form.title)
        v.maxLength(Field.TITLE, form.title, 160)
        v.maxLength(Field.DESCRIPTION, form.description, 4000)
        v.maxLength(Field.TECHNICIAN, form.technician, 120)
        val performed = Rules.parseDate(form.performedOn)
        val next = Rules.parseDate(form.nextDueOn)
        v.check(Field.PERFORMED_ON, form.performedOn.isBlank() || performed != null, Issue.INVALID_FORMAT)
        v.check(Field.PERFORMED_ON, form.status != MaintenanceStatus.COMPLETED || performed != null, Issue.REQUIRED)
        v.check(Field.PERFORMED_ON, performed == null || !performed.isAfter(LocalDate.now(clock)) ||
            form.status != MaintenanceStatus.COMPLETED, Issue.DATE_IN_FUTURE)
        v.check(Field.NEXT_DUE_ON, form.nextDueOn.isBlank() || next != null, Issue.INVALID_FORMAT)
        v.check(Field.NEXT_DUE_ON, next == null || performed == null || !next.isBefore(performed), Issue.DATE_ORDER)
        val cost = Rules.parseMoney(form.cost)
        v.check(Field.COST, form.cost.isBlank() || cost != null, Issue.INVALID_NUMBER)
        v.check(Field.COST, cost == null || cost.signum() >= 0, Issue.NEGATIVE)
        val downtime = Rules.parseInt(form.downtimeMinutes)
        v.check(Field.DOWNTIME, form.downtimeMinutes.isBlank() || downtime != null, Issue.INVALID_NUMBER)
        v.check(Field.DOWNTIME, downtime == null || downtime >= 0, Issue.NEGATIVE)
        if (v.result.isNotEmpty()) return null to v.result
        return MaintenanceInput(
            assetId = form.assetId!!, inspectionId = form.inspectionId, type = form.type, status = form.status, title = form.title.trim(),
            description = form.description.trim().ifEmpty { null }, technician = form.technician.trim().ifEmpty { null },
            performedOn = performed, nextDueOn = next, cost = cost, downtimeMinutes = downtime,
        ) to emptyMap()
    }

    suspend operator fun invoke(recordId: String?, form: MaintenanceForm): AppResult<MaintenanceRecord> {
        val (input, errors) = validate(form)
        if (input == null) return AppResult.Failure(AppError.Validation(errors))
        return if (recordId == null) repo.createRecord(input) else repo.updateRecord(recordId, input)
    }
}

data class InspectionForm(
    val assetId: String? = null,
    val inspectorName: String = "",
    val condition: InspectionCondition? = null,
    val checklist: List<ChecklistItem> = emptyList(),
    val notes: String = "",
)

class SaveInspectionUseCase(private val repo: InspectionRepository, private val clock: Clock = Clock.systemUTC()) {
    suspend operator fun invoke(form: InspectionForm): AppResult<Inspection> {
        val v = Validator()
        v.check(Field.ASSET, !form.assetId.isNullOrBlank(), Issue.REQUIRED)
        v.check(Field.CONDITION, form.condition != null, Issue.REQUIRED)
        v.maxLength(Field.INSPECTOR, form.inspectorName, 120)
        v.maxLength(Field.NOTES, form.notes, 4000)
        if (v.result.isNotEmpty()) return AppResult.Failure(AppError.Validation(v.result))
        return repo.createInspection(
            InspectionInput(
                assetId = form.assetId!!,
                inspectedAt = Instant.now(clock),
                inspectorName = form.inspectorName.trim().ifEmpty { null },
                condition = form.condition!!,
                checklist = form.checklist.filter { it.ok != null || !it.note.isNullOrBlank() },
                notes = form.notes.trim().ifEmpty { null },
            ),
        )
    }

    companion object {
        /** Suggests an overall condition from the checklist: any failed item lowers it. */
        fun suggestCondition(items: List<ChecklistItem>): InspectionCondition? {
            val answered = items.filter { it.ok != null }
            if (answered.isEmpty()) return null
            val failed = answered.count { it.ok == false }
            return when {
                failed == 0 -> InspectionCondition.GOOD
                failed == 1 -> InspectionCondition.FAIR
                failed <= 3 -> InspectionCondition.POOR
                else -> InspectionCondition.CRITICAL
            }
        }
    }
}

class SendAiMessageUseCase(private val repo: AiRepository) {
    suspend operator fun invoke(
        conversationId: String?,
        assetId: String?,
        message: String,
        provider: AiProviderId?,
    ): AppResult<AiChatReply> {
        val text = message.trim()
        if (text.isEmpty()) return AppResult.Failure(AppError.Validation(mapOf(Field.MESSAGE to Issue.REQUIRED)))
        if (text.length > MAX_CHARS) return AppResult.Failure(AppError.Validation(mapOf(Field.MESSAGE to Issue.TOO_LONG)))
        return repo.sendMessage(conversationId, assetId, text, provider)
    }

    companion object { const val MAX_CHARS = 4000 }
}
