package com.twinview.app.ui.recognition

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.load
import com.twinview.app.R
import com.twinview.app.databinding.FragmentNameplateReviewBinding
import com.twinview.app.databinding.ItemNameplateFieldBinding
import com.twinview.app.imaging.android.CaptureStore
import com.twinview.app.imaging.android.NameplateService
import com.twinview.app.imaging.core.ExtractedField
import com.twinview.app.imaging.core.FieldStatus
import com.twinview.app.imaging.core.NameplateReading
import com.twinview.app.imaging.core.NameplateReview
import com.twinview.app.imaging.core.NameplateReviewLogic
import com.twinview.app.imaging.core.ReviewDecision
import com.twinview.app.imaging.core.ReviewedField
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.collectWhileStarted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import kotlin.math.roundToInt

data class ReviewUiState(
    val loading: Boolean = true,
    val reading: NameplateReading? = null,
    val review: NameplateReview? = null,
    val sourcePhoto: File? = null,
    val saving: Boolean = false,
)

/** Loads the parsed nameplate of one capture session and saves the user's review on the device. */
class NameplateReviewViewModel(
    private val store: CaptureStore,
    private val nameplates: NameplateService,
    handle: SavedStateHandle,
) : ViewModel() {
    val sessionId: String = checkNotNull(handle[NameplateReviewFragment.ARG_SESSION]) { "sessionId argument missing" }
    private val _state = MutableStateFlow(ReviewUiState())
    val state: StateFlow<ReviewUiState> = _state.asStateFlow()
    private val _saved = Channel<Unit>(Channel.BUFFERED)
    val saved = _saved.receiveAsFlow()

    init {
        viewModelScope.launch {
            val reading = nameplates.reading(sessionId)
            val review = nameplates.review(sessionId)
            val photo = withContext(Dispatchers.IO) {
                val captures = store.listCaptures(sessionId)
                val id = reading.fields.firstOrNull { it.sourceImageId != null }?.sourceImageId ?: reading.sourceImageIds.firstOrNull()
                captures.firstOrNull { it.id == id }?.let { c -> store.processedFile(sessionId, c)?.takeIf { it.exists() } ?: store.originalFile(sessionId, c) }
            }
            _state.value = ReviewUiState(loading = false, reading = reading, review = review, sourcePhoto = photo)
        }
    }

    fun save(fields: List<ReviewedField>) {
        if (_state.value.saving) return
        viewModelScope.launch {
            _state.value = _state.value.copy(saving = true)
            val review = nameplates.saveReview(sessionId, fields)
            _state.value = _state.value.copy(saving = false, review = review)
            _saved.send(Unit)
        }
    }
}

class NameplateReviewFragment : Fragment() {
    private var _b: FragmentNameplateReviewBinding? = null
    private val b get() = _b!!
    private val vm by appViewModels { c, h -> NameplateReviewViewModel(c.captureStore, c.nameplateService, h) }
    private val rows = mutableListOf<Row>()
    private var rendered = false

    private class Row(val field: ExtractedField, val view: ItemNameplateFieldBinding)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _b = FragmentNameplateReviewBinding.inflate(inflater, container, false)
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        rendered = false
        rows.clear()
        b.btnSaveReview.setOnClickListener {
            val now = Instant.now().toString()
            vm.save(rows.mapNotNull { r ->
                NameplateReviewLogic.decide(r.field, r.view.etValue.text?.toString().orEmpty(), r.view.cbConfirm.isChecked, now)
            })
        }
        collectWhileStarted(vm.state) { s ->
            b.progress.visibility = if (s.loading || s.saving) View.VISIBLE else View.GONE
            b.btnSaveReview.isEnabled = !s.loading && !s.saving && s.reading != null
            val reading = s.reading ?: return@collectWhileStarted
            // Rows hold the user's edits, so they are built once per view (edits survive later state updates).
            if (!rendered) render(reading, s.review, s.sourcePhoto)
            else rows.forEach { refreshStatus(it, s.review) }
        }
        collectWhileStarted(vm.saved) { Toast.makeText(requireContext(), R.string.review_saved, Toast.LENGTH_SHORT).show() }
    }

    private fun render(reading: NameplateReading, review: NameplateReview?, photo: File?) {
        rendered = true
        if (photo != null) {
            b.ivSource.visibility = View.VISIBLE
            b.ivSource.load(photo)
        }
        b.tvSourceInfo.text = getString(R.string.review_source_photo, reading.sourceImageIds.joinToString { it.take(8) }.ifEmpty { "-" })
        val found = reading.fields.filter { it.status != FieldStatus.NOT_FOUND }
        val missing = reading.fields.filter { it.status == FieldStatus.NOT_FOUND }
        b.tvEmpty.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        found.forEach { addRow(b.fieldsContainer, it, review) }
        b.tvMissingTitle.visibility = if (missing.isEmpty()) View.GONE else View.VISIBLE
        missing.forEach { addRow(b.missingContainer, it, review) }
        b.tvUnparsedTitle.visibility = if (reading.unparsedLines.isEmpty()) View.GONE else View.VISIBLE
        b.tvUnparsed.text = reading.unparsedLines.joinToString("\n")
    }

    private fun addRow(parent: LinearLayout, f: ExtractedField, review: NameplateReview?) {
        val rb = ItemNameplateFieldBinding.inflate(layoutInflater, parent, false)
        val previous = review?.fields?.firstOrNull { it.field == f.field }
        val row = Row(f, rb)
        rb.tvLabel.text = f.field.label + (f.unit?.takeUnless { f.field.label.contains("($it)") }?.let { " ($it)" } ?: "")
        rb.etValue.setText(NameplateReviewLogic.initialText(f, previous))
        rb.cbConfirm.isChecked = previous != null
        rb.tvDetails.text = details(f)
        rb.tvDetails.visibility = if (rb.tvDetails.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        // Editing a value means the user stands behind it.
        rb.etValue.doAfterTextChanged {
            if (rb.etValue.hasFocus() && it?.toString()?.trim() != f.value) rb.cbConfirm.isChecked = true
            refreshStatus(row, vm.state.value.review)
        }
        rb.cbConfirm.setOnCheckedChangeListener { _, _ -> refreshStatus(row, vm.state.value.review) }
        rows += row
        parent.addView(rb.root)
        refreshStatus(row, review)
    }

    private fun details(f: ExtractedField): String = buildList {
        f.rawText?.let { add(getString(R.string.review_raw, it)) }
        if (f.status == FieldStatus.CONFLICT) add(getString(R.string.review_alternatives, f.alternatives.joinToString(" / ") { it.value + (it.unit?.let { u -> " $u" } ?: "") }))
        addAll(f.notes)
    }.joinToString("\n")

    /** Chip: OCR status + confidence until the user confirms; then clearly marked as the user's value. */
    private fun refreshStatus(row: Row, review: NameplateReview?) {
        val f = row.field
        val ctx = requireContext()
        val pct = ((f.confidence ?: 0f) * 100).roundToInt()
        val now = NameplateReviewLogic.decide(f, row.view.etValue.text?.toString().orEmpty(), row.view.cbConfirm.isChecked, "")
        val saved = review?.fields?.firstOrNull { it.field == f.field }
        val (text, color) = when (now?.decision ?: if (row.view.cbConfirm.isChecked) saved?.decision else null) {
            ReviewDecision.CONFIRMED -> getString(R.string.review_status_confirmed) to R.color.tv_status_ok
            ReviewDecision.CORRECTED -> getString(R.string.review_status_corrected) to R.color.tv_status_ok
            ReviewDecision.ENTERED -> getString(R.string.review_status_entered) to R.color.tv_status_ok
            ReviewDecision.REJECTED -> getString(R.string.review_status_corrected) to R.color.tv_status_warn
            null -> when (f.status) {
                FieldStatus.EXTRACTED -> getString(R.string.review_status_extracted, pct) to R.color.tv_status_neutral
                FieldStatus.UNCERTAIN -> getString(R.string.review_status_uncertain, pct) to R.color.tv_status_warn
                FieldStatus.CONFLICT -> getString(R.string.review_status_conflict) to R.color.tv_status_bad
                FieldStatus.NOT_FOUND -> getString(R.string.review_status_not_found) to R.color.tv_status_dim
            }
        }
        row.view.tvStatus.text = text
        row.view.tvStatus.setTextColor(ContextCompat.getColor(ctx, color))
    }

    override fun onDestroyView() { super.onDestroyView(); rows.clear(); _b = null }

    companion object {
        const val ARG_SESSION = "sessionId"
    }
}
