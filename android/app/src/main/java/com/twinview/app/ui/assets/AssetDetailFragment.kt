package com.twinview.app.ui.assets

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.twinview.app.R
import com.twinview.app.core.config.AppConfig
import com.twinview.app.databinding.FragmentAssetDetailBinding
import com.twinview.app.databinding.ItemImageThumbBinding
import com.twinview.app.databinding.ItemKvBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetImage
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.Inspection
import com.twinview.app.domain.model.MaintenanceRecord
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.repository.MaintenanceRepository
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

data class ImageItem(val image: AssetImage, val url: String?)

data class AssetDetail(
    val asset: Asset,
    val images: List<ImageItem>,
    val inspections: List<Inspection>,
    val maintenance: List<MaintenanceRecord>,
)

class AssetDetailViewModel(
    handle: SavedStateHandle,
    private val assets: AssetRepository,
    private val inspections: InspectionRepository,
    private val maintenance: MaintenanceRepository,
) : ViewModel() {
    val assetId: String = checkNotNull(handle["assetId"])
    private val _state = MutableStateFlow<LoadState<AssetDetail>>(LoadState.Loading)
    val state: StateFlow<LoadState<AssetDetail>> = _state.asStateFlow()
    private val _uploading = MutableStateFlow(false)
    val uploading: StateFlow<Boolean> = _uploading.asStateFlow()
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init { load() }

    fun load() {
        val cur = _state.value
        _state.value = if (cur is LoadState.Loaded) cur.copy(refreshing = true) else LoadState.Loading
        viewModelScope.launch {
            val ins = async { inspections.listInspections(assetId).getOrNull().orEmpty().take(3) }
            val mnt = async { maintenance.listRecords(assetId).getOrNull().orEmpty().take(3) }
            val imgs = async {
                assets.listImages(assetId).getOrNull().orEmpty().map { img ->
                    async { ImageItem(img, assets.imageUrl(img.storagePath).getOrNull()) }
                }.map { it.await() }
            }
            _state.value = when (val r = assets.getAsset(assetId)) {
                is AppResult.Success -> LoadState.Loaded(AssetDetail(r.data, imgs.await(), ins.await(), mnt.await()))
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
        holder.b.root.setOnLongClickListener { onLongPress(item.image); true }
    }
}

class AssetDetailFragment : Fragment() {
    private var _b: FragmentAssetDetailBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> AssetDetailViewModel(h, c.assetRepository, c.inspectionRepository, c.maintenanceRepository) }
    private val config: AppConfig by lazy { container.config }
    private var pendingCapture: Uri? = null

    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(::upload) }
    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingCapture
        if (ok && uri != null) upload(uri)
    }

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
        b.btnInspect.setOnClickListener { nav.navigate(R.id.inspectionFormFragment, args) }
        b.btnAskAi.setOnClickListener { nav.navigate(R.id.assistantFragment, args) }
        b.btnAllInspections.setOnClickListener { nav.navigate(R.id.inspectionListFragment) }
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

    private fun bind(d: AssetDetail, images: ImageAdapter) {
        val a = d.asset
        val ctx = requireContext()
        b.tvName.text = a.name
        b.tvStatus.chip(Labels.status(ctx, a.status), Labels.statusColor(ctx, a.status))
        b.tvCriticality.chip(getString(R.string.criticality) + ": " + Labels.criticality(ctx, a.criticality), ctx.getColor(R.color.tv_silver))

        images.items = d.images
        b.tvNoImages.visibility = if (d.images.isEmpty()) View.VISIBLE else View.GONE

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

    private companion object { const val KEY_CAPTURE = "pending_capture" }
}
