package com.twinview.app.ui.assets

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.twinview.app.R
import com.twinview.app.databinding.FragmentAssetEditBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetCategory
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.Criticality
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.RecognitionRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.domain.usecase.AssetForm
import com.twinview.app.domain.usecase.AssetFormValidator
import com.twinview.app.domain.usecase.SaveAssetUseCase
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.FieldErrors
import com.twinview.app.domain.validation.Rules
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.bindChoices
import com.twinview.app.ui.common.bindFieldErrors
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.pickDate
import com.twinview.app.ui.common.render
import com.twinview.app.ui.common.showError
import com.twinview.app.ui.common.snack
import com.twinview.app.ui.recognition.MachineCaptureFragment
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID

data class AssetEditInit(
    val form: AssetForm,
    val categories: List<AssetCategory>,
    val identification: MachineIdentificationReview? = null,
)

data class MachineIdentificationField(
    val value: String?,
    val confidence: Double?,
    val source: String,
    val evidence: String?,
    val uncertainty: String?,
    val verificationStatus: String,
)

data class MachineIdentificationSpecification(
    val display: String,
    val source: String,
    val confidence: Double?,
    val evidence: String?,
    val verificationStatus: String,
)

data class IndustrialIntelligence(
    val overview: String?,
    val operatingPrinciple: String?,
    val typicalApplications: List<String>,
    val componentFunctions: List<Pair<String, String>>,
    val inspectionPoints: List<String>,
    val maintenanceConsiderations: List<String>,
    val scopeNotice: String?,
)

data class MachineIdentificationReview(
    val confidence: Double?,
    val unknownMachine: Boolean,
    val fields: Map<String, MachineIdentificationField>,
    val components: List<MachineIdentificationField>,
    val specifications: List<MachineIdentificationSpecification>,
    val industrialIntelligence: IndustrialIntelligence?,
    val uncertainty: List<String>,
) {
    companion object {
        fun parse(json: String): MachineIdentificationReview? = runCatching {
            val rootElement = JsonParser.parseString(json)
            require(rootElement.isJsonObject)
            val root = rootElement.asJsonObject
            fun string(element: com.google.gson.JsonElement?): String? = element
                ?.takeIf { !it.isJsonNull && it.isJsonPrimitive && (it.asJsonPrimitive.isString || it.asJsonPrimitive.isNumber) }
                ?.asString
            fun number(element: com.google.gson.JsonElement?): Double? = element
                ?.takeIf { !it.isJsonNull && it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                ?.asDouble
                ?.takeIf(Double::isFinite)
            fun boolean(element: com.google.gson.JsonElement?): Boolean? = element
                ?.takeIf { !it.isJsonNull && it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                ?.asBoolean
            require(string(root.get("schema")) in setOf("twinview.machine-recognition.v1", "twinview.machine-recognition.v2"))
            val fieldsObj = root.get("fields")?.takeIf { it.isJsonObject }?.asJsonObject
            fun field(obj: JsonObject?): MachineIdentificationField {
                fun value(key: String): String? = string(obj?.get(key))
                val confidence = number(obj?.get("confidence"))
                return MachineIdentificationField(
                    value = value("value"), confidence = confidence, source = value("source") ?: "none",
                    evidence = value("evidence"), uncertainty = value("uncertainty"),
                    verificationStatus = value("verification_status") ?: when (value("source")) {
                        "ocr" -> "ocr_unverified"
                        "vision" -> "visual_estimate_unverified"
                        "ocr_vision" -> "cross_checked_unverified"
                        "user" -> "user_confirmed"
                        else -> "unknown"
                    },
                )
            }
            val fields = fieldsObj?.entrySet()?.associate { (key, value) ->
                key to field(value.takeIf { it.isJsonObject }?.asJsonObject)
            }.orEmpty()
            val components = root.get("visible_components")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { item ->
                item.takeIf { it.isJsonObject }?.asJsonObject?.let(::field)
            }.orEmpty()
            val specs = root.get("technical_specifications")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { item ->
                val spec = item.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val name = string(spec.get("name")) ?: return@mapNotNull null
                val value = string(spec.get("value")) ?: return@mapNotNull null
                val unit = string(spec.get("unit")).orEmpty()
                MachineIdentificationSpecification(
                    display = "$name: $value${if (unit.isBlank()) "" else " $unit"}",
                    source = string(spec.get("source")) ?: "none",
                    confidence = number(spec.get("confidence")),
                    evidence = string(spec.get("evidence")),
                    verificationStatus = string(spec.get("verification_status")) ?: when (string(spec.get("source"))) {
                        "ocr" -> "ocr_unverified"
                        "vision" -> "visual_estimate_unverified"
                        "ocr_vision" -> "cross_checked_unverified"
                        else -> "unknown"
                    },
                )
            }.orEmpty()
            val industrial = root.get("industrial_intelligence")?.takeIf { it.isJsonObject }?.asJsonObject?.let { info ->
                fun strings(key: String) = info.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull(::string).orEmpty()
                val componentFunctions = info.get("component_functions")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { entry ->
                    val function = entry.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val component = string(function.get("component")) ?: return@mapNotNull null
                    val description = string(function.get("function")) ?: return@mapNotNull null
                    component to description
                }.orEmpty()
                IndustrialIntelligence(
                    overview = string(info.get("overview")),
                    operatingPrinciple = string(info.get("operating_principle")),
                    typicalApplications = strings("typical_applications"),
                    componentFunctions = componentFunctions,
                    inspectionPoints = strings("inspection_points"),
                    maintenanceConsiderations = strings("maintenance_considerations"),
                    scopeNotice = string(info.get("scope_notice")),
                )
            }
            val uncertainty = root.get("uncertainty")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { string(it) }.orEmpty()
            MachineIdentificationReview(
                confidence = number(root.get("confidence")),
                unknownMachine = boolean(root.get("unknown_machine")) ?: true,
                fields = fields,
                components = components,
                specifications = specs,
                industrialIntelligence = industrial,
                uncertainty = uncertainty,
            )
        }.getOrNull()
    }

    fun field(key: String) = fields[key] ?: MachineIdentificationField(null, null, "none", null, null, "unknown")
}

sealed interface AssetEditEvent {
    data class Saved(val asset: Asset, val created: Boolean) : AssetEditEvent
    data class Failed(val error: AppError) : AssetEditEvent
}

class AssetEditViewModel(
    private val handle: SavedStateHandle,
    private val repo: AssetRepository,
    private val save: SaveAssetUseCase,
    private val recognition: RecognitionRepository,
) : ViewModel() {
    val assetId: String? = handle["assetId"]
    var recognitionSessionId: String? = handle["recognitionSessionId"]
        private set
    private val _init = MutableStateFlow<LoadState<AssetEditInit>>(LoadState.Loading)
    val init: StateFlow<LoadState<AssetEditInit>> = _init.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _errors = MutableStateFlow<FieldErrors>(emptyMap())
    val errors: StateFlow<FieldErrors> = _errors.asStateFlow()
    private val _events = Channel<AssetEditEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** Current (possibly edited) values; survives configuration changes in the ViewModel. */
    var form: AssetForm = AssetForm()
        private set
    private var identification: MachineIdentificationReview? = null

    init { load() }

    fun load() {
        _init.value = LoadState.Loading
        viewModelScope.launch {
            val cats = async { repo.listCategories().getOrNull().orEmpty() }
            if (assetId == null) {
                val categories = cats.await()
                val resultJson = handle.get<String>("identificationReviewJson") ?: handle.get<String>("recognitionResultJson")
                if (resultJson != null && recognitionSessionId != null) form = applyIdentification(resultJson, categories)
                _init.value = LoadState.Loaded(AssetEditInit(form, categories, identification))
            } else when (val r = repo.getAsset(assetId)) {
                is AppResult.Success -> {
                    form = AssetFormValidator.fromAsset(r.data)
                    _init.value = LoadState.Loaded(AssetEditInit(form, cats.await()))
                }
                is AppResult.Failure -> _init.value = LoadState.Failed(r.error)
            }
        }
    }

    fun update(transform: (AssetForm) -> AssetForm) { form = transform(form) }

    fun applyMachineIdentification(sessionId: String, resultJson: String) {
        recognitionSessionId = sessionId
        val categories = (_init.value as? LoadState.Loaded)?.data?.categories.orEmpty()
        form = applyIdentification(resultJson, categories)
        handle["recognitionSessionId"] = sessionId
        handle["identificationReviewJson"] = resultJson
        _init.value = LoadState.Loaded(AssetEditInit(form, categories, identification))
    }

    private fun applyIdentification(resultJson: String, categories: List<AssetCategory>): AssetForm {
        val review = MachineIdentificationReview.parse(resultJson) ?: return form
        identification = review
        val designation = review.field("designation").value
        val type = review.field("machine_type").value
        val category = review.field("machine_category").value?.takeIf { slug -> categories.any { it.slug == slug } }
        val manufacturer = review.field("manufacturer").value ?: review.field("brand").value
        val notes = buildList {
            review.field("industrial_application").value?.let { add("Industrial application: $it") }
            if (review.components.isNotEmpty()) add("Visible components: ${review.components.mapNotNull { it.value }.joinToString(", ")}")
            review.industrialIntelligence?.let { info ->
                info.overview?.let { add("General machine overview (AI knowledge; not asset-verified): $it") }
                info.operatingPrinciple?.let { add("General operating principle (AI knowledge; not asset-verified): $it") }
                if (info.typicalApplications.isNotEmpty()) add("Typical applications (general guidance): ${info.typicalApplications.joinToString(", ")}")
                if (info.inspectionPoints.isNotEmpty()) add("Suggested inspection points (general guidance): ${info.inspectionPoints.joinToString(", ")}")
                if (info.maintenanceConsiderations.isNotEmpty()) add("Maintenance considerations (general guidance): ${info.maintenanceConsiderations.joinToString("; ")}")
                info.scopeNotice?.let { add("Industrial guidance scope: $it") }
            }
        }.joinToString("\n")
        return form.copy(
            name = designation ?: type ?: form.name,
            category = category ?: form.category,
            manufacturer = manufacturer ?: form.manufacturer,
            modelNumber = review.field("model_number").value ?: form.modelNumber,
            serialNumber = review.field("serial_number").value ?: form.serialNumber,
            specifications = review.specifications.joinToString("\n") { it.display }.ifBlank { form.specifications },
            notes = notes.ifBlank { form.notes },
        )
    }

    fun submit() {
        if (_saving.value) return
        _saving.value = true
        viewModelScope.launch {
            val result = if (assetId == null && recognitionSessionId != null) {
                val (input, errors) = AssetFormValidator.validate(form)
                if (input == null) {
                    _errors.value = errors
                    _saving.value = false
                    return@launch
                }
                recognition.confirmAsset(recognitionSessionId!!, input)
            } else save(assetId, form)
            when (val r = result) {
                is AppResult.Success -> {
                    _errors.value = emptyMap()
                    _events.send(AssetEditEvent.Saved(r.data, created = assetId == null))
                }
                is AppResult.Failure -> {
                    val fields = (r.error as? AppError.Validation)?.fields
                    _errors.value = fields.orEmpty()
                    if (fields == null) _events.send(AssetEditEvent.Failed(r.error))
                }
            }
            _saving.value = false
        }
    }
}

class AssetEditFragment : Fragment() {
    private var _b: FragmentAssetEditBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> AssetEditViewModel(h, c.assetRepository, c.saveAsset, c.recognitionRepository) }
    private var populated = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentAssetEditBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        populated = false
        if (vm.assetId != null) requireActivity().title = getString(R.string.edit_asset_title)
        b.btnIdentifyFromPhoto.visibility = if (vm.assetId == null) View.VISIBLE else View.GONE
        b.btnIdentifyFromPhoto.setOnClickListener {
            findNavController().navigate(
                R.id.machineCaptureFragment,
                bundleOf(MachineCaptureFragment.ARG_SESSION to UUID.randomUUID().toString()),
            )
        }
        b.btnSave.setOnClickListener {
            collectForm()
            if (vm.recognitionSessionId != null) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.confirm_identified_asset_title)
                    .setMessage(R.string.confirm_identified_asset_message)
                    .setPositiveButton(R.string.confirm_save_asset) { _, _ -> vm.submit() }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            } else vm.submit()
        }
        val pick = { pickDate(R.string.installation_date, Rules.parseDate(b.etInstallDate.text?.toString())) { b.etInstallDate.setText(it) } }
        b.etInstallDate.setOnClickListener { pick() }
        b.tilInstallDate.setEndIconOnClickListener { pick() }
        listOf(b.etName, b.etSerial, b.etManufacturer, b.etModel, b.etSpecs, b.etNotes).forEach { field ->
            field.doAfterTextChanged { refreshIdentificationSummary() }
        }

        collectWhileStarted(vm.init) { s ->
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.form.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded && !populated) { populate(s.data); populated = true }
        }
        collectWhileStarted(vm.saving) { saving ->
            b.btnSave.isEnabled = !saving
            b.progress.visibility = if (saving) View.VISIBLE else View.GONE
        }
        collectWhileStarted(vm.errors) { errs ->
            bindFieldErrors(
                requireContext(), errs,
                mapOf(
                    Field.ASSET_NAME to b.tilName, Field.SERIAL_NUMBER to b.tilSerial, Field.MANUFACTURER to b.tilManufacturer,
                    Field.MODEL_NUMBER to b.tilModel, Field.LOCATION to b.tilLocation, Field.INSTALLATION_DATE to b.tilInstallDate,
                    Field.SPECIFICATIONS to b.tilSpecs, Field.NOTES to b.tilNotes,
                ),
            )
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                is AssetEditEvent.Saved -> {
                    snack(getString(R.string.asset_saved))
                    val nav = findNavController()
                    if (e.created) {
                        nav.navigate(
                            R.id.assetDetailFragment, bundleOf("assetId" to e.asset.id),
                            NavOptions.Builder().setPopUpTo(R.id.assetEditFragment, true).build(),
                        )
                    } else nav.popBackStack()
                }
                is AssetEditEvent.Failed -> showError(e.error)
            }
        }
        val savedState = findNavController().currentBackStackEntry?.savedStateHandle
        savedState?.getLiveData<String>("recognitionResultJson")?.observe(viewLifecycleOwner) { json ->
            val sessionId = savedState.get<String>("recognitionSessionId")
            if (!json.isNullOrBlank() && !sessionId.isNullOrBlank()) {
                populated = false
                vm.applyMachineIdentification(sessionId, json)
                savedState.remove<String>("recognitionSessionId")
                savedState.remove<String>("recognitionResultJson")
            }
        }
    }

    private fun populate(init: AssetEditInit) {
        val f = vm.form
        b.etName.setText(f.name)
        b.etSerial.setText(f.serialNumber)
        b.etManufacturer.setText(f.manufacturer)
        b.etModel.setText(f.modelNumber)
        b.etLocation.setText(f.location)
        b.etInstallDate.setText(f.installationDate)
        b.etSpecs.setText(f.specifications)
        b.etNotes.setText(f.notes)
        b.tvRecognitionSummary.visibility = if (init.identification == null) View.GONE else View.VISIBLE
        refreshIdentificationSummary(init.identification, init.categories)
        b.btnSave.setText(if (vm.recognitionSessionId != null) R.string.confirm_save_asset else R.string.save)
        val ctx = requireContext()

        val cats = init.categories
        b.acCategory.bindChoices(cats.map { it.label }, cats.indexOfFirst { it.slug == f.category }.takeIf { it >= 0 }) { i ->
            vm.update { it.copy(category = cats[i].slug) }
            refreshIdentificationSummary()
        }
        val statuses = AssetStatus.entries
        b.acStatus.bindChoices(statuses.map { Labels.status(ctx, it) }, statuses.indexOf(f.status)) { i ->
            vm.update { it.copy(status = statuses[i]) }
        }
        val crit = Criticality.entries
        b.acCriticality.bindChoices(crit.map { Labels.criticality(ctx, it) }, crit.indexOf(f.criticality)) { i ->
            vm.update { it.copy(criticality = crit[i]) }
        }
    }

    private fun refreshIdentificationSummary(
        review: MachineIdentificationReview? = (vm.init.value as? LoadState.Loaded)?.data?.identification,
        categories: List<AssetCategory> = (vm.init.value as? LoadState.Loaded)?.data?.categories.orEmpty(),
    ) {
        if (review == null || _b == null) return
        fun source(field: MachineIdentificationField): String = when (field.source) {
            "ocr" -> "OCR"
            "ocr_vision" -> "AI + OCR"
            "vision" -> "AI visual / inference"
            "user" -> "User entered"
            else -> "Not found"
        }
        fun confidence(field: MachineIdentificationField): String = buildString {
            field.confidence?.let { append(" · AI estimate ${(it * 100).toInt()}%") }
            append(" · ${field.verificationStatus.replace('_', ' ')}")
            field.evidence?.takeIf(String::isNotBlank)?.let { append(" · Evidence: $it") }
        }
        val initialName = review.field("designation").value ?: review.field("machine_type").value
        val initialManufacturer = review.field("manufacturer").value ?: review.field("brand").value
        val initialCategory = review.field("machine_category").value
        val nameField = if (review.field("designation").value != null) review.field("designation") else review.field("machine_type")
        val rows = listOf(
            Triple("Asset name / designation", nameField, b.etName.text?.toString().orEmpty() != initialName.orEmpty()),
            Triple("Category", review.field("machine_category"), (vm.form.category ?: "") != (initialCategory ?: "")),
            Triple("Manufacturer", review.field("manufacturer").let { if (it.value == null) review.field("brand") else it }, b.etManufacturer.text?.toString().orEmpty() != initialManufacturer.orEmpty()),
            Triple("Model number", review.field("model_number"), b.etModel.text?.toString().orEmpty() != review.field("model_number").value.orEmpty()),
            Triple("Serial number", review.field("serial_number"), b.etSerial.text?.toString().orEmpty() != review.field("serial_number").value.orEmpty()),
        )
        val lines = mutableListOf<String>()
        val overallConfidence = review.confidence?.let { "${(it * 100).toInt()}% model confidence" } ?: "model confidence unavailable"
        lines += "Groq Vision estimate: $overallConfidence${if (review.unknownMachine) " · machine not identified" else ""}. Review each value before saving."
        rows.forEach { (label, field, changed) ->
            val value = when (label) {
                "Category" -> field.value?.let { slug -> categories.firstOrNull { it.slug == slug }?.label ?: slug }
                else -> field.value
            }
            val provenance = if (changed) "User corrected" else source(field) + confidence(field)
            lines += "$label: ${value ?: "Not found"} · $provenance"
        }
        val currentNoteLines = b.etNotes.text?.toString().orEmpty().lines().map(String::trim)
        fun noteWasChanged(label: String, value: String): Boolean =
            currentNoteLines.none { it.equals("$label: $value", ignoreCase = true) }
        review.field("industrial_application").value?.let {
            val field = review.field("industrial_application")
            val changed = noteWasChanged("Industrial application", it)
            lines += "Industrial application: $it · ${if (changed) "User corrected" else source(field) + confidence(field)}"
        }
        if (review.specifications.isNotEmpty()) {
            val initialSpecs = review.specifications.joinToString("\n") { it.display }
            val changed = b.etSpecs.text?.toString().orEmpty() != initialSpecs
            lines += if (changed) "Technical specifications: ${b.etSpecs.text?.toString().orEmpty()} · User corrected"
            else "Technical specifications: " + review.specifications.joinToString("; ") {
                "${it.display} · ${when (it.source) { "ocr" -> "OCR"; "ocr_vision" -> "AI + OCR"; "vision" -> "AI visual"; else -> "Not found" }}${it.confidence?.let { c -> " ${(c * 100).toInt()}%" }.orEmpty()} · ${it.verificationStatus.replace('_', ' ')}${it.evidence?.let { e -> " · Evidence: $e" }.orEmpty()}"
            }
        } else if (b.etSpecs.text?.isNotBlank() == true) {
            lines += "Technical specifications: ${b.etSpecs.text} · User entered"
        }
        val componentNames = review.components.mapNotNull { it.value }.take(8)
        if (componentNames.isNotEmpty()) {
            val changed = noteWasChanged("Visible components", review.components.mapNotNull { it.value }.joinToString(", "))
            val provenance = if (changed) "User corrected" else review.components.take(8).joinToString(", ") { source(it) + confidence(it) }
            lines += "Visible components: ${componentNames.joinToString(", ")} · $provenance"
        }
        review.industrialIntelligence?.let { info ->
            lines += "General industrial intelligence (not verified for this asset)"
            info.overview?.let { lines += "Overview: $it" }
            info.operatingPrinciple?.let { lines += "Operating principle: $it" }
            if (info.componentFunctions.isNotEmpty()) lines += "Component functions: ${info.componentFunctions.take(6).joinToString("; ") { (component, function) -> "$component: $function" }}"
            if (info.typicalApplications.isNotEmpty()) lines += "Typical applications: ${info.typicalApplications.take(6).joinToString(", ")}"
            if (info.inspectionPoints.isNotEmpty()) lines += "Inspection points: ${info.inspectionPoints.take(6).joinToString("; ")}"
            if (info.maintenanceConsiderations.isNotEmpty()) lines += "Maintenance considerations: ${info.maintenanceConsiderations.take(6).joinToString("; ")}"
            info.scopeNotice?.let { lines += it }
        }
        val uncertainty = review.uncertainty + review.fields.values.mapNotNull { it.uncertainty }.distinct()
        if (uncertainty.isNotEmpty()) lines += "Uncertainty: ${uncertainty.distinct().take(4).joinToString("; ")}"
        b.tvRecognitionSummary.text = lines.joinToString("\n")
        b.tvRecognitionSummary.visibility = View.VISIBLE
    }

    /** Copies the text fields into the ViewModel's form before validation. */
    private fun collectForm() {
        vm.update {
            it.copy(
                name = b.etName.text.toString(),
                serialNumber = b.etSerial.text.toString(),
                manufacturer = b.etManufacturer.text.toString(),
                modelNumber = b.etModel.text.toString(),
                location = b.etLocation.text.toString(),
                installationDate = b.etInstallDate.text.toString(),
                specifications = b.etSpecs.text.toString(),
                notes = b.etNotes.text.toString(),
            )
        }
    }

    override fun onDestroyView() {
        if (_b != null && populated) collectForm()
        super.onDestroyView()
        _b = null
    }
}
