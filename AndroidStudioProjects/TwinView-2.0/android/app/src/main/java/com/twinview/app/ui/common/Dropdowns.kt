package com.twinview.app.ui.common

import android.widget.ArrayAdapter
import com.google.android.material.textfield.MaterialAutoCompleteTextView

/**
 * Exposed-dropdown helper: shows [labels], preselects [selected] and reports the chosen index.
 * Typing is disabled in XML (inputType="none"), so the text always matches an entry.
 */
fun MaterialAutoCompleteTextView.bindChoices(labels: List<String>, selected: Int?, onSelected: (Int) -> Unit) {
    setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, labels))
    setText(selected?.let { labels.getOrNull(it) }.orEmpty(), false)
    setOnItemClickListener { _, _, position, _ -> onSelected(position) }
}
