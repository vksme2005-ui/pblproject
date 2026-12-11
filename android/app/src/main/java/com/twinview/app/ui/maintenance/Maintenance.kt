package com.twinview.app.ui.maintenance

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import com.twinview.app.R
import com.twinview.app.databinding.FragmentMaintenanceEditBinding
import com.twinview.app.databinding.FragmentRecordListBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.InspectionCondition
import com.twinview.app.domain.model.MaintenanceRecord
import com.twinview.app.domain.model.MaintenanceStatus
import com.twinview.app.domain.model.MaintenanceType
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.repository.MaintenanceRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.domain.usecase.MaintenanceForm
import com.twinview.app.domain.usecase.SaveMaintenanceUseCase
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.FieldErrors
import com.twinview.app.domain.validation.Rules
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.RecordAdapter
import com.twinview.app.ui.common.Rows
import com.twinview.app.ui.common.UiEvent
import com.twinview.app.ui.common.UiText
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.bindChoices
import com.twinview.app.ui.common.bindFieldErrors
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.confirm
import com.twinview.app.ui.common.pickDate
import com.twinview.app.ui.common.render
import com.twinview.app.ui.common.showError
import com.twinview.app.ui.common.snack
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.time.LocalDate

// ---------------------------------------------------------------- list

class MaintenanceListViewModel(handle: SavedStateHandle, private val repo: MaintenanceRepository) : ViewModel() {
    val assetId: String? = handle["assetId"]
    private val _state = MutableStateFlow<LoadState<List<MaintenanceRecord>>>(LoadState.Loading)
    val state: StateFlow<LoadState<List<MaintenanceRecord>>> = _state.asStateFlow()

    init { load() }

    fun load() {
        val cur = _state.value
        _state.value = if (cur is LoadState.Loaded) cur.copy(refreshing = true) else LoadState.Loading
        viewModelScope.launch {
            _state.value = when (val r = repo.listRecords(assetId)) {
                is AppResult.Success -> LoadState.Loaded(r.data)
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }
}

class MaintenanceListFragment : Fragment() {
    private var _b: FragmentRecordListBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> MaintenanceListViewModel(h, c.maintenanceRepository) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentRecordListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val showAsset = vm.assetId == null
        val adapter = RecordAdapter<MaintenanceRecord>({ it.id }, { row, m -> Rows.maintenance(row, m, showAsset) }) {
            findNavController().navigate(R.id.maintenanceEditFragment, bundleOf("recordId" to it.id))
        }
        b.list.adapter = adapter
        b.fabAdd.setText(R.string.add_maintenance)
        b.fabAdd.setOnClickListener { findNavController().navigate(R.id.maintenanceEditFragment, bundleOf("assetId" to vm.assetId)) }
        b.swipe.setOnRefreshListener { vm.load() }
        collectWhileStarted(vm.state) { s ->
            b.swipe.isRefreshing = s is LoadState.Loaded && s.refreshing
            val items = (s as? LoadState.Loaded)?.data.orEmpty()
            b.state.render(s, items.isEmpty(), getString(R.string.no_maintenance_yet)) { vm.load() }
            adapter.submitList(items)
        }
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}

// ---------------------------------------------------------------- edit

class MaintenanceEditViewModel(
    handle: SavedStateHandle,
    private val repo: MaintenanceRepository,
    private val assets: AssetRepository,
    private val inspections: InspectionRepository,
    private val save: SaveMaintenanceUseCase,
    /** Localized "Follow-up: <condition> inspection" title (built from the application context). */
    private val followUpTitle: (InspectionCondition) -> String,
) : ViewModel() {
    val recordId: String? = handle["recordId"]
    private val presetAssetId: String? = handle["assetId"]
    private val inspectionId: String? = handle["inspectionId"]

    data class Init(val assets: List<Asset>)

    private val _init = MutableStateFlow<LoadState<Init>>(LoadState.Loading)
    val init: StateFlow<LoadState<Init>> = _init.asStateFlow()
    private val _errors = MutableStateFlow<FieldErrors>(emptyMap())
    val errors: StateFlow<FieldErrors> = _errors.asStateFlow()
    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()
    private val _events = Channel<UiEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    var form = MaintenanceForm(assetId = presetAssetId, inspectionId = inspectionId)
        private set

    init { load() }

    fun load() {
        _init.value = LoadState.Loading
        viewModelScope.launch {
            val assetList = async { assets.listAssets() }
            if (recordId != null) {
                when (val r = repo.getRecord(recordId)) {
                    is AppResult.Success -> form = r.data.toForm()
                    is AppResult.Failure -> { _init.value = LoadState.Failed(r.error); return@launch }
                }
            } else if (inspectionId != null) {
                inspections.getInspection(inspectionId).getOrNull()?.let { ins ->
                    form = form.copy(
                        type = MaintenanceType.INSPECTION_FOLLOW_UP,
                        status = MaintenanceStatus.SCHEDULED,
                        title = followUpTitle(ins.condition),
                        description = ins.aiSummary ?: ins.notes.orEmpty(),
                    )
                }
            }
            _init.value = when (val a = assetList.await()) {
                is AppResult.Success -> LoadState.Loaded(Init(a.data))
                is AppResult.Failure -> LoadState.Failed(a.error)
            }
        }
    }

    fun update(t: (MaintenanceForm) -> MaintenanceForm) { form = t(form) }

    fun submit() {
        if (_saving.value) return
        _saving.value = true
        viewModelScope.launch {
            when (val r = save(recordId, form)) {
                is AppResult.Success -> {
                    _errors.value = emptyMap()
                    _events.send(UiEvent.Message(UiText.Res(R.string.maintenance_saved)))
                    _events.send(UiEvent.NavigateBack)
                }
                is AppResult.Failure -> {
                    val f = (r.error as? AppError.Validation)?.fields
                    _errors.value = f.orEmpty()
                    if (f == null) _events.send(UiEvent.Error(r.error))
                }
            }
            _saving.value = false
        }
    }

    fun delete() {
        val id = recordId ?: return
        viewModelScope.launch {
            when (val r = repo.deleteRecord(id)) {
                is AppResult.Success -> { _events.send(UiEvent.Message(UiText.Res(R.string.deleted))); _events.send(UiEvent.NavigateBack) }
                is AppResult.Failure -> _events.send(UiEvent.Error(r.error))
            }
        }
    }

    private fun MaintenanceRecord.toForm() = MaintenanceForm(
        assetId = assetId, inspectionId = inspectionId, type = type, status = status, title = title,
        description = description.orEmpty(), technician = technician.orEmpty(),
        performedOn = performedOn?.toString().orEmpty(), nextDueOn = nextDueOn?.toString().orEmpty(),
        cost = cost?.toPlainString().orEmpty(), downtimeMinutes = downtimeMinutes?.toString().orEmpty(),
    )
}

class MaintenanceEditFragment : Fragment() {
    private var _b: FragmentMaintenanceEditBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h ->
        val app = requireContext().applicationContext
        MaintenanceEditViewModel(h, c.maintenanceRepository, c.assetRepository, c.inspectionRepository, c.saveMaintenance) { cond ->
            app.getString(R.string.follow_up_title, Labels.condition(app, cond))
        }
    }
    private var populated = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentMaintenanceEditBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        populated = false
        val ctx = requireContext()
        if (vm.recordId != null) requireActivity().title = getString(R.string.edit_maintenance)
        b.btnDelete.visibility = if (vm.recordId != null) View.VISIBLE else View.GONE
        b.btnDelete.setOnClickListener { confirm(R.string.delete, getString(R.string.delete_maintenance_confirm), R.string.delete) { vm.delete() } }
        b.btnSave.setOnClickListener { collectForm(); vm.submit() }
        datePicker(b.etPerformed, b.tilPerformed, R.string.performed_on)
        datePicker(b.etNextDue, b.tilNextDue, R.string.next_due_on)

        collectWhileStarted(vm.init) { s ->
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.form.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded && !populated) { populate(s.data.assets); populated = true }
        }
        collectWhileStarted(vm.errors) { errs ->
            bindFieldErrors(
                ctx, errs,
                mapOf(
                    Field.ASSET to b.tilAsset, Field.TITLE to b.tilTitle, Field.PERFORMED_ON to b.tilPerformed,
                    Field.NEXT_DUE_ON to b.tilNextDue, Field.TECHNICIAN to b.tilTechnician, Field.COST to b.tilCost,
                    Field.DOWNTIME to b.tilDowntime, Field.DESCRIPTION to b.tilDescription,
                ),
            )
        }
        collectWhileStarted(vm.saving) { saving ->
            b.btnSave.isEnabled = !saving
            b.progress.visibility = if (saving) View.VISIBLE else View.GONE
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

    private fun datePicker(et: com.google.android.material.textfield.TextInputEditText,
                           til: com.google.android.material.textfield.TextInputLayout, title: Int) {
        val open = { pickDate(title, Rules.parseDate(et.text?.toString()) ?: LocalDate.now()) { et.setText(it) } }
        et.setOnClickListener { open() }
        til.setEndIconOnClickListener { open() }
    }

    private fun populate(assets: List<Asset>) {
        val ctx = requireContext()
        val f = vm.form
        b.etTitle.setText(f.title)
        b.etDescription.setText(f.description)
        b.etTechnician.setText(f.technician)
        b.etPerformed.setText(f.performedOn.ifEmpty { if (vm.recordId == null && f.status == MaintenanceStatus.COMPLETED) LocalDate.now().toString() else "" })
        b.etNextDue.setText(f.nextDueOn)
        b.etCost.setText(f.cost)
        b.etDowntime.setText(f.downtimeMinutes)

        b.acAsset.bindChoices(assets.map { "${it.name} · ${it.serialNumber}" }, assets.indexOfFirst { it.id == f.assetId }.takeIf { it >= 0 }) { i ->
            vm.update { it.copy(assetId = assets[i].id) }
        }
        b.tilAsset.isEnabled = vm.recordId == null
        val types = MaintenanceType.entries
        b.acType.bindChoices(types.map { Labels.maintenanceType(ctx, it) }, types.indexOf(f.type)) { i -> vm.update { it.copy(type = types[i]) } }
        val statuses = MaintenanceStatus.entries
        b.acStatus.bindChoices(statuses.map { Labels.maintenanceStatus(ctx, it) }, statuses.indexOf(f.status)) { i ->
            vm.update { it.copy(status = statuses[i]) }
        }
    }

    private fun collectForm() {
        vm.update {
            it.copy(
                title = b.etTitle.text.toString(),
                description = b.etDescription.text.toString(),
                technician = b.etTechnician.text.toString(),
                performedOn = b.etPerformed.text.toString(),
                nextDueOn = b.etNextDue.text.toString(),
                cost = b.etCost.text.toString(),
                downtimeMinutes = b.etDowntime.text.toString(),
            )
        }
    }

    override fun onDestroyView() {
        if (_b != null && populated) collectForm()
        super.onDestroyView()
        _b = null
    }
}
