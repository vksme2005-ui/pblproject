package com.twinview.app.ui.reports

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.twinview.app.R
import com.twinview.app.databinding.FragmentReportsBinding
import com.twinview.app.databinding.ItemReportBinding
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.DashboardSummary
import com.twinview.app.domain.model.Report
import com.twinview.app.domain.model.ReportRequest
import com.twinview.app.domain.model.ReportStatus
import com.twinview.app.domain.model.ReportType
import com.twinview.app.domain.repository.ReportRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.getOrNull
import com.twinview.app.domain.validation.Rules
import com.twinview.app.ui.common.Formats
import com.twinview.app.ui.common.Labels
import com.twinview.app.ui.common.LoadState
import com.twinview.app.ui.common.Rows
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.bindChoices
import com.twinview.app.ui.common.chip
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

data class ReportsData(val summary: DashboardSummary, val reports: List<Report>)

sealed interface ReportsEvent {
    data class Error(val error: AppError) : ReportsEvent
    data class Open(val url: String) : ReportsEvent
    data object Generated : ReportsEvent
}

class ReportsViewModel(private val repo: ReportRepository) : ViewModel() {
    private val _state = MutableStateFlow<LoadState<ReportsData>>(LoadState.Loading)
    val state: StateFlow<LoadState<ReportsData>> = _state.asStateFlow()
    private val _generating = MutableStateFlow(false)
    val generating: StateFlow<Boolean> = _generating.asStateFlow()
    private val _events = Channel<ReportsEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    var type: ReportType = ReportType.ASSET_REGISTER

    init { load() }

    fun load() {
        val cur = _state.value
        _state.value = if (cur is LoadState.Loaded) cur.copy(refreshing = true) else LoadState.Loading
        viewModelScope.launch {
            val reports = async { repo.listReports().getOrNull().orEmpty() }
            _state.value = when (val s = repo.dashboardSummary()) {
                is AppResult.Success -> LoadState.Loaded(ReportsData(s.data, reports.await()))
                is AppResult.Failure -> LoadState.Failed(s.error)
            }
        }
    }

    fun generate(title: String, from: String, to: String) {
        if (_generating.value) return
        _generating.value = true
        viewModelScope.launch {
            val req = ReportRequest(type, title.trim().ifEmpty { null }, Rules.parseDate(from), Rules.parseDate(to), null)
            when (val r = repo.generateReport(req)) {
                is AppResult.Success -> { _events.send(ReportsEvent.Generated); load() }
                is AppResult.Failure -> _events.send(ReportsEvent.Error(r.error))
            }
            _generating.value = false
        }
    }

    fun download(report: Report) = viewModelScope.launch {
        when (val r = repo.downloadUrl(report)) {
            is AppResult.Success -> _events.send(ReportsEvent.Open(r.data))
            is AppResult.Failure -> _events.send(ReportsEvent.Error(r.error))
        }
    }

    fun delete(report: Report) = viewModelScope.launch {
        when (val r = repo.deleteReport(report)) {
            is AppResult.Success -> load()
            is AppResult.Failure -> _events.send(ReportsEvent.Error(r.error))
        }
    }
}

class ReportsFragment : Fragment() {
    private var _b: FragmentReportsBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, _ -> ReportsViewModel(c.reportRepository) }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentReportsBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()
        b.tileAssets.tvLabel.setText(R.string.total_assets)
        b.tileInspections.tvLabel.setText(R.string.inspections_30d)
        b.tileAi.tvLabel.setText(R.string.ai_requests_30d)
        b.swipe.setOnRefreshListener { vm.load() }

        val types = ReportType.entries
        b.acType.bindChoices(types.map { Labels.reportType(ctx, it) }, types.indexOf(vm.type)) { vm.type = types[it] }
        b.etFrom.setOnClickListener { pickDate(R.string.report_from, Rules.parseDate(b.etFrom.text?.toString())) { b.etFrom.setText(it) } }
        b.etTo.setOnClickListener { pickDate(R.string.report_to, Rules.parseDate(b.etTo.text?.toString())) { b.etTo.setText(it) } }
        b.btnGenerate.setOnClickListener {
            vm.generate(b.etTitle.text.toString(), b.etFrom.text.toString(), b.etTo.text.toString())
        }

        collectWhileStarted(vm.state) { s ->
            b.swipe.isRefreshing = s is LoadState.Loaded && s.refreshing
            b.state.render(s, isEmpty = false, emptyText = "") { vm.load() }
            b.content.visibility = if (s is LoadState.Loaded) View.VISIBLE else View.GONE
            if (s is LoadState.Loaded) bind(s.data)
        }
        collectWhileStarted(vm.generating) { busy ->
            b.progressGenerate.visibility = if (busy) View.VISIBLE else View.GONE
            b.btnGenerate.isEnabled = !busy
            b.btnGenerate.setText(if (busy) R.string.report_generating else R.string.generate_report)
        }
        collectWhileStarted(vm.events) { e ->
            when (e) {
                is ReportsEvent.Error -> showError(e.error)
                ReportsEvent.Generated -> snack(getString(R.string.report_ready))
                is ReportsEvent.Open -> try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url)))
                } catch (_: ActivityNotFoundException) {
                    snack(getString(R.string.no_app_to_open))
                }
            }
        }
    }

    private fun bind(d: ReportsData) {
        val ctx = requireContext()
        val s = d.summary
        b.tileAssets.tvValue.text = s.totalAssets.toString()
        b.tileInspections.tvValue.text = s.inspections30d.toString()
        b.tileAi.tvValue.text = s.aiRequests30d.toString()
        b.statusBars.removeAllViews()
        AssetStatus.entries.forEach { st -> Rows.statBar(b.statusBars, Labels.status(ctx, st), s.statusBreakdown[st] ?: 0, s.totalAssets) }

        b.reportRows.removeAllViews()
        b.tvNoReports.visibility = if (d.reports.isEmpty()) View.VISIBLE else View.GONE
        d.reports.forEach { r ->
            val row = ItemReportBinding.inflate(layoutInflater, b.reportRows, true)
            row.tvTitle.text = r.title
            val color = ctx.getColor(
                when (r.status) {
                    ReportStatus.READY -> R.color.tv_status_ok
                    ReportStatus.FAILED -> R.color.tv_status_bad
                    ReportStatus.PENDING -> R.color.tv_copper
                },
            )
            row.tvStatus.chip(Labels.reportStatus(ctx, r.status), color)
            row.tvSubtitle.text = "${Labels.reportType(ctx, r.type)} · ${Formats.dateTime(r.createdAt)}"
            row.tvSummary.text = r.rowCount?.let { getString(R.string.report_rows, it, summaryLine(r.summary)) } ?: r.errorMessage.orEmpty()
            row.btnDownload.isEnabled = r.status == ReportStatus.READY
            row.btnDownload.setOnClickListener { vm.download(r) }
            row.btnDelete.setOnClickListener { confirm(R.string.delete, getString(R.string.delete_report_confirm), R.string.delete) { vm.delete(r) } }
        }
    }

    /** Compact one-line rendering of the server-computed summary object. */
    private fun summaryLine(summary: Map<String, Any?>): String =
        summary.entries.filter { it.value !is Map<*, *> }.joinToString(", ") { (k, v) ->
            val value = (v as? Double)?.let { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() } ?: v.toString()
            "${k.replace('_', ' ')}: $value"
        }

    override fun onDestroyView() { super.onDestroyView(); _b = null }
}
