package com.twinview.app.ui.dashboard

import com.twinview.app.core.sync.RefreshGate
import com.twinview.app.core.sync.DataChanges
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import com.twinview.app.R
import com.twinview.app.databinding.FragmentDashboardBinding
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.DashboardSummary
import com.twinview.app.domain.model.InspectionCondition
import com.twinview.app.domain.repository.ProfileRepository
import com.twinview.app.domain.repository.ReportRepository
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.ui.common.Formats
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.Rows
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.render
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class DashboardData(val summary: DashboardSummary, val displayName: String?)

class DashboardViewModel(
    private val reports: ReportRepository,
    private val profiles: ProfileRepository,
    private val changes: DataChanges,
) : ViewModel() {
    private val gate = RefreshGate()
    private val _state = MutableStateFlow<LoadState<DashboardData>>(LoadState.Loading)
    val state: StateFlow<LoadState<DashboardData>> = _state.asStateFlow()

    init { load() }

    fun load() {
        val current = _state.value
        _state.value = if (current is LoadState.Loaded) current.copy(refreshing = true) else LoadState.Loading
        gate.started(changes.version)
        viewModelScope.launch {
            val name = async { profiles.getProfile().getOrNull()?.fullName?.takeIf { it.isNotBlank() } }
            val r = reports.dashboardSummary()
            gate.finished(r is AppResult.Success)
            _state.value = when (r) {
                is AppResult.Success -> LoadState.Loaded(DashboardData(r.data, name.await()))
                is AppResult.Failure -> LoadState.Failed(r.error)
            }
        }
    }

    /** Screen became visible again: reload only if data changed or the last load is stale. */
    fun onVisible() {
        if (gate.shouldRefresh(changes.version)) load()
    }
}

class DashboardFragment : Fragment() {
    private var _b: FragmentDashboardBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> DashboardViewModel(c.reportRepository, c.profileRepository, c.dataChanges) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentDashboardBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        b.tileTotal.tvLabel.setText(R.string.total_assets)
        b.tileActive.tvLabel.setText(R.string.active_assets)
        b.tileAttention.tvLabel.setText(R.string.needs_attention)
        b.tileInspections.tvLabel.setText(R.string.inspections_30d)

        b.swipe.setOnRefreshListener { vm.load() }
        val nav = findNavController()
        b.btnNewInspection.setOnClickListener { nav.navigate(R.id.inspectionFormFragment) }
        b.btnAddAsset.setOnClickListener { nav.navigate(R.id.assetEditFragment) }
        b.btnLogMaintenance.setOnClickListener { nav.navigate(R.id.maintenanceEditFragment) }
        b.btnAskAi.setOnClickListener { nav.navigate(R.id.assistantFragment) }
        b.btnDinoComparison.setOnClickListener {
            nav.navigate(R.id.dinoComparisonFragment)
        }
        b.cardMaintenance.setOnClickListener { nav.navigate(R.id.maintenanceListFragment) }
        b.tileTotal.root.setOnClickListener { nav.navigate(R.id.assetListFragment) }
        b.tileInspections.root.setOnClickListener { nav.navigate(R.id.inspectionListFragment) }

        collectWhileStarted(vm.state) { s ->
            b.swipe.isRefreshing = s is LoadState.Loaded && s.refreshing
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.content.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded) bind(s.data)
        }
    }

    private fun bind(d: DashboardData) {
        val s = d.summary
        val ctx = requireContext()
        b.tvGreeting.text = d.displayName?.let { getString(R.string.greeting, it) } ?: getString(R.string.greeting_generic)
        b.tileTotal.tvValue.text = s.totalAssets.toString()
        b.tileActive.tvValue.text = s.activeAssets.toString()
        b.tileAttention.tvValue.text = s.attentionAssets.toString()
        b.tileInspections.tvValue.text = s.inspections30d.toString()

        if (s.maintenanceOverdue == 0 && s.maintenanceDue14d == 0) {
            b.tvOverdue.setText(R.string.maintenance_all_clear)
            b.tvDueSoon.text = ""
        } else {
            b.tvOverdue.text = getString(R.string.maintenance_overdue, s.maintenanceOverdue)
            b.tvDueSoon.text = getString(R.string.maintenance_due_soon, s.maintenanceDue14d)
        }

        b.statusBars.removeAllViews()
        AssetStatus.entries.forEach { st ->
            Rows.statBar(b.statusBars, Labels.status(ctx, st), s.statusBreakdown[st] ?: 0, s.totalAssets)
        }

        b.activityList.removeAllViews()
        b.tvNoActivity.visibility = if (s.recentActivity.isEmpty()) View.VISIBLE else View.GONE
        s.recentActivity.take(6).forEach { a ->
            val row = Rows.inflateRecord(b.activityList)
            val isInspection = a.kind == "inspection"
            row.tvTitle.text = a.assetName
            row.tvSubtitle.text = getString(
                if (isInspection) R.string.activity_inspection else R.string.activity_maintenance,
                Formats.dateOf(a.at),
            )
            row.tvBody.visibility = View.VISIBLE
            row.tvBody.text = if (isInspection) Labels.condition(ctx, InspectionCondition.from(a.detail)) else a.detail
            row.root.setOnClickListener {
                if (isInspection) findNavController().navigate(R.id.inspectionDetailFragment, bundleOf("inspectionId" to a.id))
                else findNavController().navigate(R.id.maintenanceEditFragment, bundleOf("recordId" to a.id))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.onVisible() // reload on return only if data changed or is stale
    }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
