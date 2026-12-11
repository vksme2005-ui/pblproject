package com.twinview.app.ui.assets

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.provider.OpenableColumns
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.twinview.app.R
import com.twinview.app.core.config.AppConfig
import com.twinview.app.databinding.FragmentAssetDetailBinding
import com.twinview.app.databinding.ItemImageThumbBinding
import com.twinview.app.databinding.ItemKvBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetImage
import com.twinview.app.domain.model.AssetDocument
import com.twinview.app.domain.model.AssetIntelligenceSummary
import com.twinview.app.domain.model.AssetTimelineEvent
import com.twinview.app.domain.model.RecognitionProfile
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.Inspection
import com.twinview.app.domain.model.MaintenanceRecord
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.repository.MaintenanceRepository
import com.twinview.app.domain.repository.RecognitionRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.ui.common.Formats
import com.twinview.app.ui.common.ImageCompressor
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.Rows
import com.twinview.app.ui.common.UiEvent
import com.twinview.app.ui.common.UiText
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.chip
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.confirm
import com.twinview.app.ui.common.container
import com.twinview.app.ui.common.render
import com.twinview.app.ui.common.showError
import com.twinview.app.ui.common.snack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.ByteArrayOutputStream

data class ImageItem(val image: AssetImage?, val url: String?, val title: String = "")

data class AssetDetail(
    val asset: Asset,
    val images: List<ImageItem>,
    val inspections: List<Inspection>,
    val maintenance: List<MaintenanceRecord>,
    val documents: List<AssetDocument>,
    val timeline: List<AssetTimelineEvent>,
    val summary: AssetIntelligenceSummary?,
    val recognitions: List<RecognitionProfile>,
    val documentsError: AppError?,
    val timelineError: AppError?,
    val summaryError: AppError?,
    val recognitionError: AppError?,
)

class AssetDetailViewModel(
    handle: SavedStateHandle,
    private val assets: AssetRepository,
    private val inspections: InspectionRepository,
    private val maintenance: MaintenanceRepository,
    private val recognition: RecognitionRepository,
) : ViewModel() {
    val assetId: String = checkNotNull(handle["assetId"])
    private val _state = MutableStateFlow<LoadState<AssetDetail>>(LoadState.Loading)
    val state: StateFlow<LoadState<AssetDetail>> = _state.asStateFlow()
    private val _uploading = MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading.asStateFlow()
    private val _uploadingDocument = MutableStateFlow(false)
    val uploadingDocument: StateFlow<Boolean> = _uploadingDocument.asStateFlow()
    private val _generatingSummary = MutableStateFlow(false)
    val generatingSummary: StateFlow<Boolean> = _generatingSummary.asStateFlow()
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    fun load() {
        val cur = _state.value
        _state.value = if (cur is LoadState.Loaded) cur.copy(refreshing = true) else LoadState.Loading
        viewModelScope.launch {
            val ins = async { inspections.listInspections(assetId) }
            val mnt = async { maintenance.listRecords(assetId) }
            val imgs = async {
                assets.listImages(assetId).getOrNull().orEmpty().map { img ->
                    async { ImageItem(img, assets.imageUrl(img.storagePath).getOrNull(), "Asset photo") }
                }.map { it.await() }
            }
            val docs = async { assets.listDocuments(assetId) }
            val timeline = async { assets.listTimeline(assetId) }
            val summary = async { assets.getIntelligenceSummary(assetId) }
            val recognitions = async { recognition.listForAsset(assetId) }
            _state.value = when (val r = assets.getAsset(assetId)) {
                is AppResult.Success -> {
                    val insResult = ins.await()
                    val mntResult = mnt.await()
                    val docsResult = docs.await()
                    val timelineResult = timeline.await()
                    val summaryResult = summary.await()
                    val recognitionResult = recognitions.await()
                    val profileImages = (recognitionResult as? AppResult.Success)?.data.orEmpty().flatMap { profile ->
                        profile.images.flatMap { photo ->
                            buildList {
                                photo.originalUrl?.let { add(ImageItem(null, it, "${profile.session.status} · ${photo.kind} original")) }
                                photo.processedUrl?.let { add(ImageItem(null, it, "${photo.kind} processed")) }
                            }
                        }
                    }
                    LoadState.Loaded(
                        AssetDetail(
                            asset = r.data,
                            images = imgs.await() + profileImages,
                            inspections = insResult.getOrNull().orEmpty(),
                            maintenance = mntResult.getOrNull().orEmpty(),
                            documents = docsResult.getOrNull().orEmpty(),
                            timeline = timelineResult.getOrNull().orEmpty(),
                            summary = summaryResult.getOrNull(),
                            recognitions = recognitionResult.getOrNull().orEmpty(),
                            documentsError = (docsResult as? AppResult.Failure)?.error,
                            timelineError = (timelineResult as? AppResult.Failure)?.error,
                            summaryError = (summaryResult as? AppResult.Failure)?.error,
                            recognitionError = (recognitionResult as? AppResult.Failure)?.error,
                        ),
                    )
                }
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }

    fun uploadImage(compress: suspend () -> com.twinview.app.ui.common.CompressedImage?) {
        if (_uploading.value) return
        _uploading.value = true
        viewModelScope.launch {
            val img = compress()
            if (img == null) {
                _events.send(UiEvent.Message(UiText.Res(R.string.error_image)))
            } else when (val r = assets.addImage(assetId, img.jpeg, img.width, img.height)) {
                is AppResult.Success -> { _events.send(UiEvent.Message(UiText.Res(R.string.image_uploaded))); load() }
                is AppResult.Failure -> _events.send(UiEvent.Error(r.error))
            }
            _uploading.value = false
        }
    }

    fun deleteImage(image: AssetImage) = mutate({ assets.deleteImage(image) }) { load() }

    fun uploadDocument(fileName: String, mimeType: String, bytes: suspend () -> ByteArray?) {
        if (_uploadingDocument.value) return
        _uploadingDocument.value = true
        viewModelScope.launch {
            val content = runCatching { bytes() }.getOrNull()
            if (content == null) {
                _events.send(UiEvent.Error(AppError.Rejected("The selected document could not be read or exceeds 25 MB.")))
            } else when (val result = assets.addDocument(assetId, fileName, mimeType, content)) {
                is AppResult.Success -> { _events.send(UiEvent.Message(UiText.Res(R.string.document_uploaded))); load() }
                is AppResult.Failure -> _events.send(UiEvent.Error(result.error))
            }
            _uploadingDocument.value = false
        }
    }

    fun deleteDocument(document: AssetDocument) = mutate({ assets.deleteDocument(document) }) { load() }

    fun generateSummary() {
        if (_generatingSummary.value) return
        _generatingSummary.value = true
        viewModelScope.launch {
            when (val result = assets.generateIntelligenceSummary(assetId)) {
                is AppResult.Success -> { _events.send(UiEvent.Message(UiText.Res(R.string.asset_summary_saved))); load() }
                is AppResult.Failure -> _events.send(UiEvent.Error(result.error))
            }
            _generatingSummary.value = false
        }
    }

    fun setStatus(status: AssetStatus) = mutate({ assets.updateStatus(assetId, status) }) {
        _events.trySend(UiEvent.Message(UiText.Res(R.string.status_changed, listOf(UiText.Res(Labels.statusRes(status))))))
        load()
    }

    fun deleteAsset() = mutate({ assets.deleteAsset(assetId) }) {
        _events.trySend(UiEvent.Message(UiText.Res(R.string.asset_deleted)))
        _events.trySend(UiEvent.NavigateBack)
    }

    private fun <T> mutate(block: suspend () -> AppResult<T>, onSuccess: (T) -> Unit) {
        viewModelScope.launch {
            when (val r = block()) {
                is AppResult.Success -> onSuccess(r.data)
                is AppResult.Failure -> _events.send(UiEvent.Error(r.error))
            }
        }
    }
}

class ImageAdapter(
    private val onLongPress: (AssetImage) -> Unit,
) : RecyclerView.Adapter<ImageAdapter.VH>() {
    var items: List<ImageItem> = emptyList()
        set(value) { field = value; notifyDataSetChanged() }

    class VH(val b: ItemImageThumbBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemImageThumbBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.b.ivThumb.load(item.url) {
            crossfade(true)
            error(R.drawable.ic_image)
            placeholder(R.drawable.ic_image)
        }
        holder.b.tvCaption.text = item.title
        holder.b.root.setOnLongClickListener {
            val image = item.image
            if (image == null) false else { onLongPress(image); true }
        }
    }
}

class AssetDetailFragment : Fragment() {
    private var _b: FragmentAssetDetailBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> AssetDetailViewModel(h, c.assetRepository, c.inspectionRepository, c.maintenanceRepository, c.recognitionRepository) }
    private val config: AppConfig by lazy { container.config }
    private var pendingCapture: Uri? = null

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::upload) }
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingCapture
        if (ok && uri != null) upload(uri)
    }
    private val pickDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::uploadDocument) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentAssetDetailBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        pendingCapture = savedInstanceState?.getString(KEY_CAPTURE)?.let(Uri::parse)
        val images = ImageAdapter { img ->
            confirm(R.string.delete, getString(R.string.delete_image_confirm), R.string.delete) { vm.deleteImage(img) }
        }
        b.rvImages.adapter = images
        b.swipe.setOnRefreshListener { vm.load() }
        val nav = findNavController()
        val args = bundleOf("assetId" to vm.assetId)
        b.btnAddPhoto.setOnClickListener { choosePhotoSource() }
        b.btnUploadDocument.setOnClickListener { pickDocument.launch(DOCUMENT_MIME_TYPES) }
        b.btnGenerateSummary.setOnClickListener { vm.generateSummary() }
        b.btnInspect.setOnClickListener { nav.navigate(R.id.inspectionFormFragment, args) }
        b.btnAskAi.setOnClickListener { nav.navigate(R.id.assistantFragment, args) }
        b.btnAllInspections.setOnClickListener { nav.navigate(R.id.inspectionListFragment, args) }
        b.btnAllMaintenance.setOnClickListener { nav.navigate(R.id.maintenanceListFragment, args) }
        b.btnLogMaintenance.setOnClickListener { nav.navigate(R.id.maintenanceEditFragment, args) }
        b.btnEdit.setOnClickListener { nav.navigate(R.id.assetEditFragment, args) }

        collectWhileStarted(vm.state) { s ->
            b.swipe.isRefreshing = s is LoadState.Loaded && s.refreshing
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.content.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded) bind(s.data, images)
            if (s is LoadState.Failed && s.error == AppError.NotFound) nav.popBackStack()
        }
        collectWhileStarted(vm.uploading) { up ->
            b.progressUpload.visibility = if (up) View.VISIBLE else View.GONE
            b.btnAddPhoto.isEnabled = !up
        }
        collectWhileStarted(vm.uploadingDocument) { up ->
            b.progressDocument.visibility = if (up) View.VISIBLE else View.GONE
            b.btnUploadDocument.isEnabled = !up
        }
        collectWhileStarted(vm.generatingSummary) { generating ->
            b.progressSummary.visibility = if (generating) View.VISIBLE else View.GONE
            b.btnGenerateSummary.isEnabled = !generating
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                is UiEvent.Message -> snack(e.text.resolve(requireContext()))
                is UiEvent.Error -> showError(e.error)
                UiEvent.NavigateBack -> nav.popBackStack()
                else -> Unit
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingCapture?.let { outState.putString(KEY_CAPTURE, it.toString()) }
    }

    override fun onStart() {
        super.onStart()
        // Inspection / maintenance forms may have saved while this fragment was stopped.
        vm.load()
    }

    private fun bind(d: AssetDetail, images: ImageAdapter) {
        val a = d.asset
        val ctx = requireContext()
        b.tvName.text = a.name
        b.tvStatus.chip(Labels.status(ctx, a.status), Labels.statusColor(ctx, a.status))
        b.tvCriticality.chip(getString(R.string.criticality) + ": " + Labels.criticality(ctx, a.criticality), ctx.getColor(R.color.tv_silver))

        images.items = d.images
        b.tvNoImages.visibility = if (d.images.isEmpty()) View.VISIBLE else View.GONE

        b.tvAiSummary.text = d.summary?.summary ?: getString(R.string.no_asset_summary)
        b.tvAiSummaryMeta.visibility = if (d.summary == null) View.GONE else View.VISIBLE
        d.summary?.let { s ->
            val stale = d.timeline.maxOfOrNull { it.at }?.isAfter(s.generatedAt) == true
            b.tvAiSummaryMeta.text = getString(
                if (stale) R.string.summary_stale else R.string.summary_generated_at,
                Formats.dateTime(s.generatedAt),
                s.provider?.name?.lowercase() ?: s.model,
            )
        }
        if (d.summaryError != null) {
            b.tvAiSummaryMeta.visibility = View.VISIBLE
            b.tvAiSummaryMeta.text = getString(R.string.summary_unavailable)
        }

        bindRecognition(d)
        bindTimeline(d)
        bindDocuments(d)

        b.profileRows.removeAllViews()
        val unknown = getString(R.string.not_recorded)
        listOf(
            R.string.category to (a.category ?: unknown),
            R.string.manufacturer to (a.manufacturer ?: unknown),
            R.string.model_number to (a.modelNumber ?: unknown),
            R.string.serial_number to a.serialNumber,
            R.string.location to (a.location ?: unknown),
            R.string.installation_date to (a.installationDate?.let(Formats::date) ?: unknown),
            R.string.label_created to Formats.dateTime(a.createdAt),
            R.string.label_updated to Formats.dateTime(a.updatedAt),
        ).forEach { (k, v) -> kv(b.profileRows, getString(k), v) }
        a.notes?.takeIf { it.isNotBlank() }?.let { kv(b.profileRows, getString(R.string.notes), it) }

        b.specRows.removeAllViews()
        if (a.specifications.isEmpty()) kv(b.specRows, getString(R.string.no_specifications), "")
        else a.specifications.forEach { (k, v) -> kv(b.specRows, k, v) }

        b.inspectionRows.removeAllViews()
        if (d.inspections.isEmpty()) caption(b.inspectionRows, R.string.no_inspections_for_asset)
        d.inspections.forEach { i ->
            val row = Rows.inflateRecord(b.inspectionRows)
            Rows.inspection(row, i, showAsset = false)
            row.root.setOnClickListener { findNavController().navigate(R.id.inspectionDetailFragment, bundleOf("inspectionId" to i.id)) }
        }

        b.maintenanceRows.removeAllViews()
        if (d.maintenance.isEmpty()) caption(b.maintenanceRows, R.string.no_maintenance_for_asset)
        d.maintenance.forEach { m ->
            val row = Rows.inflateRecord(b.maintenanceRows)
            Rows.maintenance(row, m, showAsset = false)
            row.root.setOnClickListener { findNavController().navigate(R.id.maintenanceEditFragment, bundleOf("recordId" to m.id)) }
        }

        b.btnChangeStatus.setOnClickListener {
            val statuses = AssetStatus.entries
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.change_status)
                .setSingleChoiceItems(statuses.map { Labels.status(ctx, it) }.toTypedArray(), statuses.indexOf(a.status)) { dlg, which ->
                    dlg.dismiss()
                    if (statuses[which] != a.status) vm.setStatus(statuses[which])
                }
                .show()
        }
        b.btnDelete.setOnClickListener {
            confirm(R.string.delete_asset, getString(R.string.delete_asset_confirm, a.name), R.string.delete) { vm.deleteAsset() }
        }
    }

    private fun bindRecognition(d: AssetDetail) {
        b.recognitionRows.removeAllViews()
        d.recognitions.forEach { profile ->
            val session = profile.session
            val result = runCatching { session.recognitionResultJson?.let { JsonParser.parseString(it).asJsonObject } }.getOrNull()
            val confidence = result?.get("confidence")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asFloat
            val engine = session.recognitionEngine ?: getString(R.string.unknown)
            val recognizedAt = session.createdAt?.let(Formats::dateTime) ?: getString(R.string.unknown)
            val head = getString(R.string.recognized_on, recognizedAt, engine)
            kv(b.recognitionRows, getString(R.string.recognition_status), session.status)
            caption(b.recognitionRows, head)
            if (result == null) {
                caption(b.recognitionRows, getString(R.string.recognition_result_unavailable))
            }
            confidence?.let { kv(b.recognitionRows, getString(R.string.confidence), getString(R.string.recognition_confidence, (it * 100).toInt())) }
            if (result?.get("unknown_machine")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
                caption(b.recognitionRows, getString(R.string.unknown_machine_review))
            }

            val fields = result?.get("reviewed_fields")?.takeIf { it.isJsonObject }?.asJsonObject
                ?: result?.get("fields")?.takeIf { it.isJsonObject }?.asJsonObject
            fun renderRecognitionField(label: String, field: JsonObject) {
                val value = jsonValue(field.get("value")) ?: return
                val source = field.get("source")?.takeIf { it.isJsonPrimitive }?.asString ?: "unknown"
                val fieldConfidence = field.get("confidence")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asFloat
                val suffix = fieldConfidence?.let { "${(it * 100).toInt()}%" } ?: getString(R.string.not_scored)
                kv(b.recognitionRows, label, getString(R.string.recognition_field_line, value, source, suffix))
                field.get("verification_status")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                    ?.let { caption(b.recognitionRows, "Verification: ${it.replace('_', ' ')}") }
                field.get("evidence")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                    ?.let { caption(b.recognitionRows, "Evidence: $it") }
                field.get("uncertainty")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
                    ?.let { caption(b.recognitionRows, getString(R.string.recognition_uncertainty, it)) }
            }
            FIELD_LABELS.forEach { (key, label) ->
                fields?.get(key)?.takeIf { it.isJsonObject }?.asJsonObject?.let { renderRecognitionField(label, it) }
            }
            result?.get("visual_description")?.takeIf { it.isJsonObject }?.asJsonObject?.let {
                renderRecognitionField(getString(R.string.visual_description), it)
            }
            result?.get("visible_components")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach {
                if (it.isJsonObject) renderRecognitionField(getString(R.string.visible_components), it.asJsonObject)
            }
            result?.get("visible_damage")?.takeIf { it.isJsonArray }?.asJsonArray?.let { damage ->
                if (damage.size() == 0) {
                    caption(b.recognitionRows, getString(R.string.no_visible_damage_assessed))
                } else {
                    damage.forEach {
                        if (it.isJsonObject) renderRecognitionField(getString(R.string.visible_damage), it.asJsonObject)
                    }
                }
            }
            result?.get("technical_specifications")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach {
                if (it.isJsonObject) {
                    val spec = it.asJsonObject
                    val name = spec.get("name")?.takeIf { value -> value.isJsonPrimitive }?.asString.orEmpty()
                    val value = spec.get("value")?.takeIf { value -> value.isJsonPrimitive && !value.isJsonNull }?.asString.orEmpty()
                    val unit = spec.get("unit")?.takeIf { value -> value.isJsonPrimitive && !value.isJsonNull }?.asString?.takeIf(String::isNotBlank)
                    if (name.isNotBlank() && value.isNotBlank()) {
                        val field = spec.deepCopy().apply { addProperty("value", listOfNotNull(value, unit).joinToString(" ")) }
                        renderRecognitionField(name, field)
                    }
                }
            }

            result?.get("industrial_intelligence")?.takeIf { it.isJsonObject }?.asJsonObject?.let { info ->
                caption(b.recognitionRows, "General industrial intelligence · not verified for this asset")
                fun text(key: String) = info.get(key)?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf(String::isNotBlank)
                text("overview")?.let { caption(b.recognitionRows, "Overview: $it") }
                text("operating_principle")?.let { caption(b.recognitionRows, "Operating principle: $it") }
                listOf("typical_applications" to "Typical applications", "inspection_points" to "Inspection points", "maintenance_considerations" to "Maintenance considerations").forEach { (key, label) ->
                    info.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { value ->
                        value.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString?.takeIf(String::isNotBlank)
                    }?.takeIf { it.isNotEmpty() }?.let { caption(b.recognitionRows, "$label: ${it.joinToString("; ")}") }
                }
                info.get("component_functions")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { entry ->
                    if (entry.isJsonObject) {
                        val item = entry.asJsonObject
                        val component = item.get("component")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                        val function = item.get("function")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                        if (component.isNotBlank() && function.isNotBlank()) caption(b.recognitionRows, "General function · $component: $function")
                    }
                }
                text("scope_notice")?.let { caption(b.recognitionRows, it) }
            }

            val ocr = session.ocrResultsJson?.let(::extractOcrText).orEmpty()
            ocr.forEach { text -> kv(b.recognitionRows, getString(R.string.ocr_context), text) }
            result?.get("uncertainty")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach { uncertainty ->
                if (uncertainty.isJsonPrimitive && uncertainty.asJsonPrimitive.asString.isNotBlank()) {
                    caption(b.recognitionRows, getString(R.string.recognition_uncertainty, uncertainty.asString))
                }
            }
            if (profile.images.isNotEmpty()) {
                caption(b.recognitionRows, getString(R.string.recognition_images_saved, profile.images.size))
            }
        }
        b.tvNoRecognition.visibility = if (d.recognitions.isEmpty() && d.recognitionError == null) View.VISIBLE else View.GONE
        b.tvRecognitionUnavailable.visibility = if (d.recognitionError == null) View.GONE else View.VISIBLE
        if (d.recognitionError != null) {
            b.tvRecognitionUnavailable.text = getString(
                if (d.recognitionError is AppError.BackendNotReady) R.string.recognition_history_unavailable else R.string.history_load_retry,
            )
        }
    }

    private fun bindTimeline(d: AssetDetail) {
        b.timelineRows.removeAllViews()
        d.timeline.forEach { event ->
            val detail = listOfNotNull(event.detail?.takeIf(String::isNotBlank), Formats.dateTime(event.at)).joinToString(" · ")
            kv(b.timelineRows, event.title, detail)
        }
        b.tvNoTimeline.visibility = if (d.timeline.isEmpty() && d.timelineError == null) View.VISIBLE else View.GONE
        b.tvTimelineUnavailable.visibility = if (d.timelineError == null) View.GONE else View.VISIBLE
        if (d.timelineError != null) {
            b.tvTimelineUnavailable.text = getString(
                if (d.timelineError is AppError.BackendNotReady) R.string.asset_timeline_unavailable else R.string.history_load_retry,
            )
        }
    }

    private fun bindDocuments(d: AssetDetail) {
        b.documentRows.removeAllViews()
        d.documents.forEach { doc ->
            val row = android.widget.TextView(requireContext()).apply {
                setTextAppearance(R.style.TwinView_Body)
                text = getString(R.string.document_size, doc.fileName, Formats.dateTime(doc.uploadedAt))
                setPadding(0, 12, 0, 12)
                isClickable = true
                isFocusable = true
                setOnClickListener { openDocument(doc) }
                setOnLongClickListener {
                    confirm(R.string.delete, getString(R.string.document_delete_confirm), R.string.delete) { vm.deleteDocument(doc) }
                    true
                }
            }
            b.documentRows.addView(row)
        }
        b.tvNoDocuments.visibility = if (d.documents.isEmpty() && d.documentsError == null) View.VISIBLE else View.GONE
        b.tvDocumentsUnavailable.visibility = if (d.documentsError == null) View.GONE else View.VISIBLE
        if (d.documentsError != null) {
            b.tvDocumentsUnavailable.text = getString(
                if (d.documentsError is AppError.BackendNotReady) R.string.asset_documents_unavailable else R.string.history_load_retry,
            )
        }
    }

    private fun openDocument(document: AssetDocument) {
        viewLifecycleOwner.lifecycleScope.launch {
            when (val result = container.assetRepository.documentUrl(document.storagePath)) {
                is AppResult.Success -> runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.data)))
                }.onFailure { showError(AppError.Unknown(it.message)) }
                is AppResult.Failure -> showError(result.error)
            }
        }
    }

    private fun uploadDocument(uri: Uri) {
        val resolver = requireContext().contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        } ?: uri.lastPathSegment ?: getString(R.string.asset_document_description)
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val appContext = requireContext().applicationContext
        vm.uploadDocument(name, mime) { withContext(Dispatchers.IO) { readDocument(appContext.contentResolver, uri) } }
    }

    private fun readDocument(resolver: android.content.ContentResolver, uri: Uri): ByteArray? {
        val input = resolver.openInputStream(uri) ?: return null
        return input.use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_DOCUMENT_BYTES) return null
                output.write(buffer, 0, read)
            }
            output.toByteArray().takeIf { it.isNotEmpty() }
        }
    }

    private fun jsonValue(element: JsonElement?): String? = when {
        element == null || element.isJsonNull -> null
        element.isJsonPrimitive -> element.asString.takeIf(String::isNotBlank)
        else -> element.toString().takeIf { it != "[]" && it != "{}" }
    }

    private fun extractOcrText(json: String): List<String> {
        val found = linkedSetOf<String>()
        fun walk(element: JsonElement, key: String = "", depth: Int = 0) {
            if (depth > 8 || found.size >= 5) return
            when {
                element.isJsonObject -> element.asJsonObject.entrySet().forEach { (childKey, child) -> walk(child, childKey, depth + 1) }
                element.isJsonArray -> element.asJsonArray.forEach { walk(it, key, depth + 1) }
                element.isJsonPrimitive && element.asJsonPrimitive.isString &&
                    (key.contains("text", true) || key.contains("recognized", true) || key.contains("raw", true)) ->
                    element.asString.trim().takeIf(String::isNotBlank)?.take(500)?.let(found::add)
            }
        }
        runCatching { walk(JsonParser.parseString(json)) }
        return found.toList()
    }

    private fun kv(parent: ViewGroup, key: String, value: String) {
        val row = ItemKvBinding.inflate(layoutInflater, parent, true)
        row.tvKey.text = key
        row.tvValue.text = value
    }

    private fun caption(parent: ViewGroup, text: Int) {
        val tv = android.widget.TextView(requireContext())
        tv.setTextAppearance(R.style.TwinView_Caption)
        tv.setText(text)
        tv.setPadding(0, 8, 0, 0)
        parent.addView(tv)
    }

    private fun caption(parent: ViewGroup, text: String) {
        val tv = android.widget.TextView(requireContext())
        tv.setTextAppearance(R.style.TwinView_Caption)
        tv.text = text
        tv.setPadding(0, 8, 0, 0)
        parent.addView(tv)
    }

    private fun choosePhotoSource() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.add_photo)
            .setItems(arrayOf(getString(R.string.take_photo), getString(R.string.choose_from_gallery))) { _, which ->
                if (which == 0) capture() else pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            .show()
    }

    private fun capture() {
        val dir = File(requireContext().cacheDir, "captures").apply { mkdirs() }
        val file = File.createTempFile("capture_", ".jpg", dir)
        val uri = FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.fileprovider", file)
        pendingCapture = uri
        runCatching { takePicture.launch(uri) }.onFailure { showError(AppError.Unknown(it.message)) }
    }

    private fun upload(uri: Uri) {
        val appContext = requireContext().applicationContext
        val maxEdge = config.maxImageEdgePx
        vm.uploadImage {
            withContext(Dispatchers.IO) { runCatching { ImageCompressor.compress(appContext, uri, maxEdge) }.getOrNull() }
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }

    private companion object {
        const val KEY_CAPTURE = "pending_capture"
        const val MAX_DOCUMENT_BYTES = 25 * 1024 * 1024
        val DOCUMENT_MIME_TYPES = arrayOf(
            "application/pdf", "text/plain", "text/csv",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        )
        val FIELD_LABELS = listOf(
            "machine_category" to "Machine category",
            "machine_type" to "Machine type",
            "manufacturer" to "Manufacturer",
            "brand" to "Brand",
            "model_number" to "Model number",
            "serial_number" to "Serial number",
            "designation" to "Designation",
            "industrial_application" to "Industrial application",
        )
    }
}
