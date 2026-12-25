package com.twinview.app.domain.usecase

import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetInput
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.Criticality
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.FieldErrors
import com.twinview.app.domain.validation.Issue
import com.twinview.app.domain.validation.Rules
import com.twinview.app.domain.validation.Specifications
import com.twinview.app.domain.validation.Validator
import java.time.Clock
import java.time.LocalDate

/** Raw form values exactly as typed. */
data class AssetForm(
    val name: String = "",
    val category: String? = null,
    val manufacturer: String = "",
    val modelNumber: String = "",
    val serialNumber: String = "",
    val location: String = "",
    val installationDate: String = "",
    val status: AssetStatus = AssetStatus.ACTIVE,
    val criticality: Criticality = Criticality.MEDIUM,
    val specifications: String = "",
    val notes: String = "",
)

object AssetFormValidator {
    fun validate(form: AssetForm, clock: Clock = Clock.systemDefaultZone()): Pair<AssetInput?, FieldErrors> {
        val v = Validator()
        v.required(Field.ASSET_NAME, form.name)
        v.maxLength(Field.ASSET_NAME, form.name, 120)
        v.required(Field.SERIAL_NUMBER, form.serialNumber)
        v.maxLength(Field.SERIAL_NUMBER, form.serialNumber, 80)
        v.maxLength(Field.MANUFACTURER, form.manufacturer, 120)
        v.maxLength(Field.MODEL_NUMBER, form.modelNumber, 80)
        v.maxLength(Field.LOCATION, form.location, 160)
        v.maxLength(Field.NOTES, form.notes, 4000)
        val date = Rules.parseDate(form.installationDate)
        v.check(Field.INSTALLATION_DATE, form.installationDate.isBlank() || date != null, Issue.INVALID_FORMAT)
        v.check(Field.INSTALLATION_DATE, date == null || !date.isAfter(LocalDate.now(clock)), Issue.DATE_IN_FUTURE)
        val specs = Specifications.parse(form.specifications)
        v.check(Field.SPECIFICATIONS, specs != null, Issue.INVALID_FORMAT)
        if (v.result.isNotEmpty()) return null to v.result
        return AssetInput(
            name = form.name.trim(),
            category = form.category?.takeIf { it.isNotBlank() },
            manufacturer = form.manufacturer.trim().ifEmpty { null },
            modelNumber = form.modelNumber.trim().ifEmpty { null },
            serialNumber = form.serialNumber.trim(),
            location = form.location.trim().ifEmpty { null },
            installationDate = date,
            status = form.status,
            criticality = form.criticality,
            specifications = specs!!,
            notes = form.notes.trim().ifEmpty { null },
        ) to emptyMap()
    }

    fun fromAsset(a: Asset) = AssetForm(
        name = a.name, category = a.category, manufacturer = a.manufacturer.orEmpty(),
        modelNumber = a.modelNumber.orEmpty(), serialNumber = a.serialNumber, location = a.location.orEmpty(),
        installationDate = a.installationDate?.toString().orEmpty(), status = a.status, criticality = a.criticality,
        specifications = Specifications.format(a.specifications), notes = a.notes.orEmpty(),
    )
}

class SaveAssetUseCase(private val repo: AssetRepository, private val clock: Clock = Clock.systemDefaultZone()) {
    /** Creates when [assetId] is null, otherwise updates. */
    suspend operator fun invoke(assetId: String?, form: AssetForm): AppResult<Asset> {
        val (input, errors) = AssetFormValidator.validate(form, clock)
        if (input == null) return AppResult.Failure(AppError.Validation(errors))
        return if (assetId == null) repo.createAsset(input) else repo.updateAsset(assetId, input)
    }
}

/** Case/whitespace-insensitive search across the fields a technician would type. */
object AssetSearch {
    fun filter(assets: List<Asset>, query: String, status: AssetStatus?): List<Asset> {
        val q = query.trim().lowercase()
        return assets.filter { a ->
            (status == null || a.status == status) &&
                (q.isEmpty() || listOfNotNull(a.name, a.serialNumber, a.modelNumber, a.manufacturer, a.location, a.category)
                    .any { it.lowercase().contains(q) })
        }
    }
}
