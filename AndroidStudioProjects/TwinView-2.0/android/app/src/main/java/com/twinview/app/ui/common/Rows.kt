package com.twinview.app.ui.common

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import com.twinview.app.R
import com.twinview.app.databinding.ItemRecordBinding
import com.twinview.app.databinding.ItemStatBarBinding
import com.twinview.app.domain.model.Inspection
import com.twinview.app.domain.model.MaintenanceRecord
import com.twinview.app.domain.model.MaintenanceStatus
import java.time.LocalDate

/** Binders for the shared item_record row, used by lists and by detail-screen sections. */
object Rows {
    fun inspection(b: ItemRecordBinding, i: Inspection, showAsset: Boolean) {
        val ctx = b.root.context
        val color = Labels.conditionColor(ctx, i.condition)
        b.tvTitle.text = if (showAsset) i.assetName ?: ctx.getString(R.string.dash) else Formats.dateTime(i.inspectedAt)
        b.tvChip.visibility = View.VISIBLE
        b.tvChip.chip(Labels.condition(ctx, i.condition), color)
        b.marker.setBackgroundColor(color)
        b.tvSubtitle.text = if (i.inspectorName.isNullOrBlank()) ctx.getString(R.string.inspected_at, Formats.dateTime(i.inspectedAt))
        else ctx.getString(R.string.inspected_by, Formats.dateTime(i.inspectedAt), i.inspectorName)
        val body = i.aiSummary?.takeIf { it.isNotBlank() } ?: i.notes
        b.tvBody.visibility = if (body.isNullOrBlank()) View.GONE else View.VISIBLE
        b.tvBody.text = body
    }

    fun maintenance(b: ItemRecordBinding, m: MaintenanceRecord, showAsset: Boolean, today: LocalDate = LocalDate.now()) {
        val ctx = b.root.context
        b.tvTitle.text = if (showAsset && m.assetName != null) "${m.title} · ${m.assetName}" else m.title
        val overdue = m.nextDueOn != null && m.nextDueOn.isBefore(today) && m.status != MaintenanceStatus.CANCELLED
        val chipColor = when {
            overdue -> ContextCompat.getColor(ctx, R.color.tv_status_bad)
            m.status == MaintenanceStatus.COMPLETED -> ContextCompat.getColor(ctx, R.color.tv_status_ok)
            m.status == MaintenanceStatus.CANCELLED -> ContextCompat.getColor(ctx, R.color.tv_status_neutral)
            else -> ContextCompat.getColor(ctx, R.color.tv_copper)
        }
        b.tvChip.visibility = View.VISIBLE
        b.tvChip.chip(if (overdue) ctx.getString(R.string.overdue) else Labels.maintenanceStatus(ctx, m.status), chipColor)
        b.marker.setBackgroundColor(chipColor)
        b.tvSubtitle.text = ctx.getString(
            R.string.maintenance_line,
            Labels.maintenanceType(ctx, m.type),
            Formats.date(m.performedOn),
            m.technician ?: ctx.getString(R.string.dash),
        )
        val next = m.nextDueOn?.let { ctx.getString(R.string.next_due_line, Formats.date(it)) }
        val body = listOfNotNull(m.description?.takeIf { it.isNotBlank() }, next).joinToString("\n")
        b.tvBody.visibility = if (body.isEmpty()) View.GONE else View.VISIBLE
        b.tvBody.text = body
    }

    fun statBar(parent: ViewGroup, label: String, value: Int, total: Int) {
        val bar = ItemStatBarBinding.inflate(LayoutInflater.from(parent.context), parent, true)
        bar.tvBarLabel.text = label
        bar.tvBarValue.text = value.toString()
        bar.barFill.progress = if (total <= 0) 0 else (value * 1000 / total)
    }

    fun inflateRecord(parent: ViewGroup): ItemRecordBinding =
        ItemRecordBinding.inflate(LayoutInflater.from(parent.context), parent, true)

    fun ctx(v: View): Context = v.context
}
