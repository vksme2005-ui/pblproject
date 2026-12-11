package com.twinview.app.ui.common

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.twinview.app.R
import com.twinview.app.databinding.ViewStateBinding
import com.twinview.app.domain.model.AssetStatus
import com.twinview.app.domain.model.Criticality
import com.twinview.app.domain.model.InspectionCondition
import com.twinview.app.domain.model.MaintenanceStatus
import com.twinview.app.domain.model.MaintenanceType
import com.twinview.app.domain.model.ReportStatus
import com.twinview.app.domain.model.ReportType
import com.twinview.app.domain.result.AppError
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

object Formats {
    private val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    private val dateTime = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)

    fun date(d: LocalDate?): String = d?.format(date) ?: "—"
    fun dateTime(i: Instant?): String =
        if (i == null || i == Instant.EPOCH) "—" else i.atZone(ZoneId.systemDefault()).format(dateTime)
    fun dateOf(i: Instant): String = i.atZone(ZoneId.systemDefault()).toLocalDate().format(date)
}

fun Fragment.snack(text: String, long: Boolean = false) {
    view?.let { Snackbar.make(it, text, if (long) Snackbar.LENGTH_LONG else Snackbar.LENGTH_SHORT).show() }
}

fun Fragment.showError(error: AppError) = snack(error.toMessage(requireContext()), long = true)

fun Fragment.confirm(title: Int, message: String, positive: Int, onConfirm: () -> Unit) {
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(title)
        .setMessage(message)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(positive) { _, _ -> onConfirm() }
        .show()
}

/** Opens a Material date picker; [onPicked] receives an ISO yyyy-MM-dd string. */
fun Fragment.pickDate(titleRes: Int, initial: LocalDate?, onPicked: (String) -> Unit) {
    val picker = MaterialDatePicker.Builder.datePicker()
        .setTitleText(titleRes)
        .setSelection((initial ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        .build()
    picker.addOnPositiveButtonClickListener { millis ->
        onPicked(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate().toString())
    }
    picker.show(childFragmentManager, "date")
}

/** Shared loading / empty / error panel (layout view_state.xml). */
fun ViewStateBinding.render(state: LoadState<*>, isEmpty: Boolean, emptyText: String, onRetry: () -> Unit) {
    val ctx = root.context
    when (state) {
        LoadState.Loading -> {
            root.visibility = View.VISIBLE
            stateProgress.visibility = View.VISIBLE
            stateMessage.visibility = View.GONE
            stateRetry.visibility = View.GONE
        }
        is LoadState.Failed -> {
            root.visibility = View.VISIBLE
            stateProgress.visibility = View.GONE
            stateMessage.visibility = View.VISIBLE
            stateMessage.text = state.error.toMessage(ctx)
            stateRetry.visibility = View.VISIBLE
            stateRetry.setOnClickListener { onRetry() }
        }
        is LoadState.Loaded<*> -> {
            root.visibility = if (isEmpty) View.VISIBLE else View.GONE
            stateProgress.visibility = View.GONE
            stateMessage.visibility = View.VISIBLE
            stateMessage.text = emptyText
            stateRetry.visibility = View.GONE
        }
    }
}

/** Status/condition chips: label + tinted pill background. */
object Labels {
    fun statusRes(s: AssetStatus): Int = when (s) {
        AssetStatus.ACTIVE -> R.string.status_active
        AssetStatus.INACTIVE -> R.string.status_inactive
        AssetStatus.UNDER_MAINTENANCE -> R.string.status_under_maintenance
        AssetStatus.FAULTY -> R.string.status_faulty
        AssetStatus.DECOMMISSIONED -> R.string.status_decommissioned
    }

    fun status(ctx: Context, s: AssetStatus): String = ctx.getString(statusRes(s))

    fun statusColor(ctx: Context, s: AssetStatus): Int = ContextCompat.getColor(
        ctx,
        when (s) {
            AssetStatus.ACTIVE -> R.color.tv_status_ok
            AssetStatus.INACTIVE -> R.color.tv_status_neutral
            AssetStatus.UNDER_MAINTENANCE -> R.color.tv_copper
            AssetStatus.FAULTY -> R.color.tv_status_bad
            AssetStatus.DECOMMISSIONED -> R.color.tv_status_dim
        },
    )

    fun criticality(ctx: Context, c: Criticality): String = ctx.getString(
        when (c) {
            Criticality.LOW -> R.string.criticality_low
            Criticality.MEDIUM -> R.string.criticality_medium
            Criticality.HIGH -> R.string.criticality_high
            Criticality.CRITICAL -> R.string.criticality_critical
        },
    )

    fun condition(ctx: Context, c: InspectionCondition): String = ctx.getString(
        when (c) {
            InspectionCondition.GOOD -> R.string.condition_good
            InspectionCondition.FAIR -> R.string.condition_fair
            InspectionCondition.POOR -> R.string.condition_poor
            InspectionCondition.CRITICAL -> R.string.condition_critical
        },
    )

    fun conditionColor(ctx: Context, c: InspectionCondition): Int = ContextCompat.getColor(
        ctx,
        when (c) {
            InspectionCondition.GOOD -> R.color.tv_status_ok
            InspectionCondition.FAIR -> R.color.tv_copper
            InspectionCondition.POOR -> R.color.tv_status_warn
            InspectionCondition.CRITICAL -> R.color.tv_status_bad
        },
    )

    fun maintenanceType(ctx: Context, t: MaintenanceType): String = ctx.getString(
        when (t) {
            MaintenanceType.PREVENTIVE -> R.string.mtype_preventive
            MaintenanceType.CORRECTIVE -> R.string.mtype_corrective
            MaintenanceType.PREDICTIVE -> R.string.mtype_predictive
            MaintenanceType.INSPECTION_FOLLOW_UP -> R.string.mtype_follow_up
            MaintenanceType.CALIBRATION -> R.string.mtype_calibration
            MaintenanceType.OTHER -> R.string.mtype_other
        },
    )

    fun maintenanceStatus(ctx: Context, s: MaintenanceStatus): String = ctx.getString(
        when (s) {
            MaintenanceStatus.SCHEDULED -> R.string.mstatus_scheduled
            MaintenanceStatus.IN_PROGRESS -> R.string.mstatus_in_progress
            MaintenanceStatus.COMPLETED -> R.string.mstatus_completed
            MaintenanceStatus.CANCELLED -> R.string.mstatus_cancelled
        },
    )

    fun reportType(ctx: Context, t: ReportType): String = ctx.getString(
        when (t) {
            ReportType.ASSET_REGISTER -> R.string.report_asset_register
            ReportType.MAINTENANCE_HISTORY -> R.string.report_maintenance_history
            ReportType.INSPECTION_SUMMARY -> R.string.report_inspection_summary
            ReportType.AI_USAGE -> R.string.report_ai_usage
        },
    )

    fun reportStatus(ctx: Context, s: ReportStatus): String = ctx.getString(
        when (s) {
            ReportStatus.PENDING -> R.string.report_status_pending
            ReportStatus.READY -> R.string.report_status_ready
            ReportStatus.FAILED -> R.string.report_status_failed
        },
    )
}

fun TextView.chip(text: String, color: Int) {
    this.text = text
    setTextColor(color)
    backgroundTintList = ColorStateList.valueOf(Color.argb(46, Color.red(color), Color.green(color), Color.blue(color)))
}

/** Pads a root view for system bars (edge-to-edge is enforced on targetSdk 35+). */
fun View.applySystemBarPadding(top: Boolean = true, bottom: Boolean = true) {
    val l = paddingLeft; val t = paddingTop; val r = paddingRight; val b = paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
        v.setPadding(l + bars.left, t + if (top) bars.top else 0, r + bars.right, b + if (bottom) bars.bottom else 0)
        insets
    }
}
