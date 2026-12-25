package com.twinview.app.ui.inspection

import com.twinview.app.core.sync.RefreshGate
import com.twinview.app.core.sync.DataChanges
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavOptions
import androidx.navigation.fragment.findNavController
import com.google.android.material.chip.Chip
import com.twinview.app.R
import com.twinview.app.databinding.FragmentInspectionDetailBinding
import com.twinview.app.databinding.FragmentInspectionFormBinding
import com.twinview.app.databinding.FragmentRecordListBinding
import com.twinview.app.databinding.ItemChecklistBinding
import com.twinview.app.databinding.ItemKvBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.ChecklistItem
import com.twinview.app.domain.model.DefaultChecklist
import com.twinview.app.domain.model.Inspection
import com.twinview.app.domain.model.InspectionCondition
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.usecase.InspectionForm
import com.twinview.app.domain.usecase.SaveInspectionUseCase
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.FieldErrors
import com.twinview.app.ui.common.Formats
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.RecordAdapter
import com.twinview.app.ui.common.Rows
import com.twinview.app.ui.common.UiEvent
import com.twinview.app.ui.common.UiText
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.bindChoices
import com.twinview.app.ui.common.bindFieldErrors
import com.twinview.app.ui.common.chip
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.confirm
import com.twinview.app.ui.common.render
import com.twinview.app.ui.common.showError
import com.twinview.app.ui.common.snack
import com.twinview.app.ui.common.toMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- list

class InspectionListViewModel(
    private val repo: InspectionRepository,
    private val changes: DataChanges,
    private val assetId: String?,
) : ViewModel() {
    private val gate = RefreshGate()
    private val _state = MutableStateFlow<LoadState<List<Inspection>>>(LoadState.Loading)
    val state: StateFlow<LoadState<List<Inspection>>> = _state.asStateFlow()

    init { load() }

    fun load() {
        val cur = _state.value
        _state.value = if (cur is LoadState.Loaded) cur.copy(refreshing = true) else LoadState.Loading
        gate.started(changes.version)
        viewModelScope.launch {
            val r = repo.listInspections(assetId)
            gate.finished(r is AppResult.Success)
            _state.value = when (r) {
                is AppResult.Success -> LoadState.Loaded(r.data)
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }

    /** Screen became visible again: reload only if data changed or the last load is stale. */
    fun onVisible() {
        if (gate.shouldRefresh(changes.version)) load()
    }
}

class InspectionListFragment : Fragment() {
    private var _b: FragmentRecordListBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> InspectionListViewModel(c.inspectionRepository, c.dataChanges, h["assetId"]) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentRecordListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val adapter = RecordAdapter<Inspection>({ it.id }, { row, i -> Rows.inspection(row, i, showAsset = true) }) {
            findNavController().navigate(R.id.inspectionDetailFragment, bundleOf("inspectionId" to it.id))
        }
        b.list.adapter = adapter
        b.fabAdd.setText(R.string.new_inspection)
        b.fabAdd.setOnClickListener { findNavController().navigate(R.id.inspectionFormFragment) }
        b.swipe.setOnRefreshListener { vm.load() }
        collectWhileStarted(vm.state) { s ->
            b.swipe.isRefreshing = s is LoadState.Loaded && s.refreshing
            val items = (s as? LoadState.Loaded)?.data.orEmpty()
            b.state.render(s, items.isEmpty(), getString(R.string.no_inspections_yet)) { vm.load() }
            adapter.submitList(items)
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onVisible() // reload on return only if data changed or is stale
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

// ---------------------------------------------------------------- form

class InspectionFormViewModel(
    handle: SavedStateHandle,
    private val assets: AssetRepository,
    private val save: SaveInspectionUseCase,
) : ViewModel() {
    private val presetAssetId: String? = handle["assetId"]
    private val _assets = MutableStateFlow<LoadState<List<Asset>>>(LoadState.Loading)
    val assetsState: StateFlow<LoadState<List<Asset>>> = _assets.asStateFlow()
    private val _form = MutableStateFlow(
        InspectionForm(assetId = presetAssetId, checklist = DefaultChecklist.items.map { ChecklistItem(it, null) }),
    )
    val form: StateFlow<InspectionForm> = _form.asStateFlow()
    private val _errors = MutableStateFlow<FieldErrors>(emptyMap())
    val errors: StateFlow<FieldErrors> = _errors.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** Whether the user picked the condition (then the checklist no longer overrides it). */
    private var conditionChosen = false

    init { loadAssets() }

    fun loadAssets() {
        _assets.value = LoadState.Loading
        viewModelScope.launch {
            _assets.value = when (val r = assets.listAssets()) {
                is AppResult.Success -> LoadState.Loaded(r.data)
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }

    fun selectAsset(id: String) { _form.value = _form.value.copy(assetId = id) }
    fun setInspector(name: String) { _form.value = _form.value.copy(inspectorName = name) }
    fun setNotes(text: String) { _form.value = _form.value.copy(notes = text) }

    fun setItem(index: Int, ok: Boolean?) {
        val items = _form.value.checklist.toMutableList()
        items[index] = items[index].copy(ok = ok)
        var f = _form.value.copy(checklist = items)
        if (!conditionChosen) f = f.copy(condition = SaveInspectionUseCase.suggestCondition(items))
        _form.value = f
    }

    fun setCondition(c: InspectionCondition?) {
        conditionChosen = c != null
        _form.value = _form.value.copy(condition = c)
    }

    fun submit() {
        if (_saving.value) return
        _saving.value = true
        viewModelScope.launch {
            when (val r = save(_form.value)) {
                is AppResult.Success -> {
                    _errors.value = emptyMap()
                    _events.send(UiEvent.Message(UiText.Res(R.string.inspection_saved)))
                    _events.send(UiEvent.Navigate(R.id.inspectionDetailFragment, bundleOf("inspectionId" to r.data.id)))
                }
                is AppResult.Failure -> {
                    val fields = (r.error as? AppError.Validation)?.fields
                    _errors.value = fields.orEmpty()
                    if (fields == null) _events.send(UiEvent.Error(r.error))
                }
            }
            _saving.value = false
        }
    }
}

class InspectionFormFragment : Fragment() {
    private var _b: FragmentInspectionFormBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> InspectionFormViewModel(h, c.assetRepository, c.saveInspection) }
    private val itemRows = mutableListOf<ItemChecklistBinding>()
    private val conditionChips = mutableMapOf<InspectionCondition, Chip>()
    private var binding = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentInspectionFormBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        val initial = vm.form.value
        b.etInspector.setText(initial.inspectorName)
        b.etNotes.setText(initial.notes)

        itemRows.clear()
        initial.checklist.forEachIndexed { index, item ->
            val row = ItemChecklistBinding.inflate(layoutInflater, b.checklist, true)
            row.tvItem.text = item.item
            row.toggle.addOnButtonCheckedListener { group, _, _ ->
                if (binding) return@addOnButtonCheckedListener
                vm.setItem(index, when (group.checkedButtonId) { row.btnOk.id -> true; row.btnNotOk.id -> false; else -> null })
            }
            itemRows += row
        }

        conditionChips.clear()
        InspectionCondition.entries.forEach { c ->
            val chip = Chip(ctx).apply {
                text = Labels.condition(ctx, c)
                isCheckable = true
                setOnClickListener { vm.setCondition(if (isChecked) c else null) }
            }
            conditionChips[c] = chip
            b.chipsCondition.addView(chip)
        }

        b.btnSave.setOnClickListener {
            vm.setInspector(b.etInspector.text.toString())
            vm.setNotes(b.etNotes.text.toString())
            vm.submit()
        }

        collectWhileStarted(vm.assetsState) { s ->
            val assets = (s as? LoadState.Loaded)?.data.orEmpty()
            b.state.render(s, assets.isEmpty(), getString(R.string.no_assets_to_inspect)) { vm.loadAssets() }
            b.form.visibility = if (s is LoadState.Loaded && assets.isNotEmpty()) View.VISIBLE else View.GONE
            if (assets.isNotEmpty()) {
                val labels = assets.map { "${it.name} · ${it.serialNumber}" }
                b.acAsset.bindChoices(labels, assets.indexOfFirst { it.id == vm.form.value.assetId }.takeIf { it >= 0 }) { i ->
                    vm.selectAsset(assets[i].id)
                }
            }
        }
        collectWhileStarted(vm.form) { f ->
            binding = true
            f.checklist.forEachIndexed { i, item ->
                val row = itemRows.getOrNull(i) ?: return@forEachIndexed
                val want = when (item.ok) { true -> row.btnOk.id; false -> row.btnNotOk.id; null -> View.NO_ID }
                if (row.toggle.checkedButtonId != want) {
                    if (want == View.NO_ID) row.toggle.clearChecked() else row.toggle.check(want)
                }
            }
            conditionChips.forEach { (c, chip) -> chip.isChecked = f.condition == c }
            val suggested = SaveInspectionUseCase.suggestCondition(f.checklist)
            b.tvSuggested.visibility = if (suggested != null) View.VISIBLE else View.GONE
            b.tvSuggested.text = suggested?.let { getString(R.string.condition_suggested, Labels.condition(ctx, it)) }
            binding = false
        }
        collectWhileStarted(vm.errors) { errs ->
            bindFieldErrors(ctx, errs, mapOf(Field.ASSET to b.tilAsset, Field.INSPECTOR to b.tilInspector, Field.NOTES to b.tilNotes))
            val condErr = errs[Field.CONDITION]
            b.tvConditionError.visibility = if (condErr != null) View.VISIBLE else View.GONE
            b.tvConditionError.text = condErr?.toMessage(ctx)
        }
        collectWhileStarted(vm.saving) { saving ->
            b.btnSave.isEnabled = !saving
            b.progress.visibility = if (saving) View.VISIBLE else View.GONE
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                is UiEvent.Message -> snack(e.text.resolve(ctx))
                is UiEvent.Error -> showError(e.error)
                is UiEvent.Navigate -> findNavController().navigate(
                    e.action, e.args, NavOptions.Builder().setPopUpTo(R.id.inspectionFormFragment, true).build(),
                )
                else -> Unit
            }
        }
    }

    override fun onDestroyView() {
        _b?.let {
            vm.setInspector(it.etInspector.text.toString())
            vm.setNotes(it.etNotes.text.toString())
        }
        super.onDestroyView()
        _b = null
    }
}

// ---------------------------------------------------------------- detail

class InspectionDetailViewModel(
    handle: SavedStateHandle,
    private val repo: InspectionRepository,
) : ViewModel() {
    val inspectionId: String = checkNotNull(handle["inspectionId"])
    private val _state = MutableStateFlow<LoadState<Inspection>>(LoadState.Loading)
    val state: StateFlow<LoadState<Inspection>> = _state.asStateFlow()
    private val _summarizing = MutableStateFlow(false)
    val summarizing: StateFlow<Boolean> = _summarizing.asStateFlow()
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init { load() }

    fun load() {
        viewModelScope.launch {
            _state.value = when (val r = repo.getInspection(inspectionId)) {
                is AppResult.Success -> LoadState.Loaded(r.data)
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }

    fun summarize() {
        if (_summarizing.value) return
        _summarizing.value = true
        viewModelScope.launch {
            when (val r = repo.generateAiSummary(inspectionId, null)) {
                is AppResult.Success -> load()
                is AppResult.Failure -> _events.send(UiEvent.Error(r.error))
            }
            _summarizing.value = false
        }
    }

    fun delete() {
        viewModelScope.launch {
            when (val r = repo.deleteInspection(inspectionId)) {
                is AppResult.Success -> { _events.send(UiEvent.Message(UiText.Res(R.string.deleted))); _events.send(UiEvent.NavigateBack) }
                is AppResult.Failure -> _events.send(UiEvent.Error(r.error))
            }
        }
    }
}

class InspectionDetailFragment : Fragment() {
    private var _b: FragmentInspectionDetailBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> InspectionDetailViewModel(h, c.inspectionRepository) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentInspectionDetailBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        b.btnAiSummary.setOnClickListener { vm.summarize() }
        b.btnDelete.setOnClickListener { confirm(R.string.delete, getString(R.string.delete_inspection_confirm), R.string.delete) { vm.delete() } }

        collectWhileStarted(vm.state) { s ->
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.content.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded) bind(s.data)
        }
        collectWhileStarted(vm.summarizing) { busy ->
            b.progressAi.visibility = if (busy) View.VISIBLE else View.GONE
            b.btnAiSummary.isEnabled = !busy
            if (busy) b.tvAiMeta.setText(R.string.ai_summary_generating)
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                is UiEvent.Message -> snack(e.text.resolve(ctx))
                is UiEvent.Error -> showError(e.error)
                UiEvent.NavigateBack -> findNavController().popBackStack()
                else -> Unit
            }
        }
    }

    private fun bind(i: Inspection) {
        val ctx = requireContext()
        b.tvAsset.text = i.assetName ?: getString(R.string.dash)
        b.tvAsset.setOnClickListener { findNavController().navigate(R.id.assetDetailFragment, bundleOf("assetId" to i.assetId)) }
        b.tvMeta.text = if (i.inspectorName.isNullOrBlank()) getString(R.string.inspected_at, Formats.dateTime(i.inspectedAt))
        else getString(R.string.inspected_by, Formats.dateTime(i.inspectedAt), i.inspectorName)
        b.tvCondition.chip(Labels.condition(ctx, i.condition), Labels.conditionColor(ctx, i.condition))

        b.checklistRows.removeAllViews()
        if (i.checklist.isEmpty()) kv(getString(R.string.not_recorded), "")
        i.checklist.forEach { item ->
            kv(item.item, when (item.ok) { true -> getString(R.string.item_ok); false -> getString(R.string.item_not_ok); null -> getString(R.string.dash) })
        }
        b.tvNotes.text = i.notes?.takeIf { it.isNotBlank() } ?: getString(R.string.not_recorded)

        if (i.aiSummary.isNullOrBlank()) {
            b.tvAiSummary.setText(R.string.no_ai_summary)
            b.tvAiMeta.text = ""
            b.btnAiSummary.setText(R.string.generate_ai_summary)
        } else {
            b.tvAiSummary.text = i.aiSummary
            b.tvAiMeta.text = getString(R.string.ai_summary_by, i.aiProvider?.displayName ?: "AI", i.aiModel ?: "")
            b.btnAiSummary.setText(R.string.regenerate_ai_summary)
        }

        b.btnFollowUp.visibility = if (i.condition == InspectionCondition.GOOD) View.GONE else View.VISIBLE
        b.btnFollowUp.setOnClickListener {
            findNavController().navigate(
                R.id.maintenanceEditFragment,
                bundleOf("assetId" to i.assetId, "inspectionId" to i.id),
            )
        }
    }

    private fun kv(key: String, value: String) {
        val row = ItemKvBinding.inflate(layoutInflater, b.checklistRows, true)
        row.tvKey.text = key
        row.tvValue.text = value
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
