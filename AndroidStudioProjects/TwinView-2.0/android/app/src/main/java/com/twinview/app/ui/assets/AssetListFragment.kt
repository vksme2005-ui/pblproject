package com.twinview.app.ui.assets

import com.twinview.app.core.sync.RefreshGate
import com.twinview.app.core.sync.DataChanges
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.twinview.app.R
import com.twinview.app.databinding.FragmentAssetListBinding
import com.twinview.app.databinding.ItemAssetBinding
import com.twinview.app.domain.model.Asset
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.usecase.AssetSearch
import com.twinview.app.ui.common.Formats
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.chip
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.render
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AssetListUi(val load: LoadState<List<Asset>>, val visible: List<Asset>, val total: Int)

class AssetListViewModel(private val repo: AssetRepository, private val changes: DataChanges) : ViewModel() {
    private val gate = RefreshGate()
    private val source = MutableStateFlow<LoadState<List<Asset>>>(LoadState.Loading)
    private val query = MutableStateFlow("")
    private val status = MutableStateFlow<AssetStatus?>(null)

    val ui: StateFlow<AssetListUi> = combine(source, query, status) { s, q, st ->
        val all = (s as? LoadState.Loaded)?.data.orEmpty()
        AssetListUi(s, AssetSearch.filter(all, q, st), all.size)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AssetListUi(LoadState.Loading, emptyList(), 0))

    val selectedStatus: StateFlow<AssetStatus?> = status.asStateFlow()

    init { load() }

    fun load() {
        val cur = source.value
        source.value = if (cur is LoadState.Loaded) cur.copy(refreshing = true) else LoadState.Loading
        gate.started(changes.version)
        viewModelScope.launch {
            val r = repo.listAssets()
            gate.finished(r is AppResult.Success)
            source.value = when (r) {
                is AppResult.Success -> LoadState.Loaded(r.data)
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }

    /** Screen became visible again: reload only if data changed or the last load is stale. */
    fun onVisible() {
        if (gate.shouldRefresh(changes.version)) load()
    }

    fun setQuery(q: String) { query.value = q }
    fun setStatus(s: AssetStatus?) { status.value = s }
}

class AssetAdapter(private val onClick: (Asset) -> Unit) : ListAdapter<Asset, AssetAdapter.VH>(Diff) {
    class VH(val b: ItemAssetBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemAssetBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val a = getItem(position)
        val ctx = holder.b.root.context
        holder.b.tvName.text = a.name
        holder.b.tvStatus.chip(Labels.status(ctx, a.status), Labels.statusColor(ctx, a.status))
        holder.b.tvSubtitle.text = ctx.getString(
            R.string.asset_subtitle,
            listOfNotNull(a.manufacturer, a.modelNumber).joinToString(" ").ifBlank { a.category ?: ctx.getString(R.string.dash) },
            a.serialNumber,
        )
        holder.b.tvDetails.text = listOfNotNull(a.location, Labels.criticality(ctx, a.criticality), Formats.dateTime(a.updatedAt))
            .joinToString(" · ")
        holder.b.root.setOnClickListener { onClick(a) }
    }

    object Diff : DiffUtil.ItemCallback<Asset>() {
        override fun areItemsTheSame(o: Asset, n: Asset) = o.id == n.id
        override fun areContentsTheSame(o: Asset, n: Asset) = o == n
    }
}

class AssetListFragment : Fragment() {
    private var _b: FragmentAssetListBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> AssetListViewModel(c.assetRepository, c.dataChanges) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentAssetListBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val adapter = AssetAdapter { findNavController().navigate(R.id.assetDetailFragment, bundleOf("assetId" to it.id)) }
        b.list.adapter = adapter
        b.etSearch.doAfterTextChanged { vm.setQuery(it?.toString().orEmpty()) }
        b.swipe.setOnRefreshListener { vm.load() }
        b.fabAdd.setOnClickListener { findNavController().navigate(R.id.assetEditFragment) }
        b.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 8) b.fabAdd.shrink() else if (dy < -8) b.fabAdd.extend()
            }
        })
        buildStatusChips()

        collectWhileStarted(vm.ui) { ui ->
            b.swipe.isRefreshing = ui.load is LoadState.Loaded && ui.load.refreshing
            val empty = ui.visible.isEmpty()
            b.state.render(ui.load, empty, getString(if (ui.total == 0) R.string.no_assets_yet else R.string.no_assets_match)) { vm.load() }
            adapter.submitList(ui.visible)
            b.tvCount.text = if (ui.load is LoadState.Loaded && ui.total > 0) getString(R.string.showing_n_of_m, ui.visible.size, ui.total) else ""
        }
    }

    private fun buildStatusChips() {
        val options: List<AssetStatus?> = listOf(null) + AssetStatus.entries
        options.forEach { st ->
            val chip = Chip(requireContext()).apply {
                text = st?.let { Labels.status(context, it) } ?: getString(R.string.all_statuses)
                isCheckable = true
                isChecked = vm.selectedStatus.value == st
                setOnClickListener { vm.setStatus(st) }
            }
            b.chipsStatus.addView(chip)
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onVisible() // reload on return only if data changed or is stale
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
