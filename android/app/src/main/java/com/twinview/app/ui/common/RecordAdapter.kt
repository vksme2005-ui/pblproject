package com.twinview.app.ui.common

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.twinview.app.databinding.ItemRecordBinding

/** ListAdapter over item_record rows; [bind] fills the row for each item. */
class RecordAdapter<T : Any>(
    private val id: (T) -> String,
    private val bind: (ItemRecordBinding, T) -> Unit,
    private val onClick: (T) -> Unit,
) : ListAdapter<T, RecordAdapter.VH>(
    object : DiffUtil.ItemCallback<T>() {
        override fun areItemsTheSame(o: T, n: T) = id(o) == id(n)
        @android.annotation.SuppressLint("DiffUtilEquals")
        override fun areContentsTheSame(o: T, n: T) = o == n
    },
) {
    class VH(val b: ItemRecordBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(ItemRecordBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = getItem(position)
        bind(holder.b, item)
        holder.b.root.setOnClickListener { onClick(item) }
    }
}
