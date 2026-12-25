package com.twinview.app.ui.assets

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
import com.twinview.app.R
import com.twinview.app.databinding.FragmentAssetEditBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetCategory
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.Criticality
import com.twinview.app.domain.repository.AssetRepository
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
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

data class AssetEditInit(val form: AssetForm, val categories: List<AssetCategory>)

sealed interface AssetEditEvent {
    data class Saved(val asset: Asset, val created: Boolean) : AssetEditEvent
    data class Failed(val error: AppError) : AssetEditEvent
}

class AssetEditViewModel(
    handle: SavedStateHandle,
    private val repo: AssetRepository,
    private val save: SaveAssetUseCase,
) : ViewModel() {
    val assetId: String? = handle["assetId"]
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

    init { load() }

    fun load() {
        _init.value = LoadState.Loading
        viewModelScope.launch {
            val cats = async { repo.listCategories().getOrNull().orEmpty() }
            if (assetId == null) {
                _init.value = LoadState.Loaded(AssetEditInit(form, cats.await()))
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

    fun submit() {
        if (_saving.value) return
        _saving.value = true
        viewModelScope.launch {
            when (val r = save(assetId, form)) {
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
    private val vm by appViewModels { c, h -> AssetEditViewModel(h, c.assetRepository, c.saveAsset) }
    private var populated = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentAssetEditBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        populated = false
        if (vm.assetId != null) requireActivity().title = getString(R.string.edit_asset_title)
        b.btnSave.setOnClickListener { collectForm(); vm.submit() }
        val pick = { pickDate(R.string.installation_date, Rules.parseDate(b.etInstallDate.text?.toString())) { b.etInstallDate.setText(it) } }
        b.etInstallDate.setOnClickListener { pick() }
        b.tilInstallDate.setEndIconOnClickListener { pick() }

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
        val ctx = requireContext()

        val cats = init.categories
        b.acCategory.bindChoices(cats.map { it.label }, cats.indexOfFirst { it.slug == f.category }.takeIf { it >= 0 }) { i ->
            vm.update { it.copy(category = cats[i].slug) }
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
