
package com.twinview.app.ui.recognition

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.twinview.app.R
import com.twinview.app.databinding.FragmentMachineCaptureBinding
import com.twinview.app.databinding.ItemCaptureBinding
import com.twinview.app.imaging.android.CaptureProcessor
import com.twinview.app.imaging.android.CaptureStore
import com.twinview.app.imaging.android.IngestResult
import com.twinview.app.imaging.android.RecognitionSync
import com.twinview.app.domain.repository.DinoRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.model.MachineIdentificationReply
import com.twinview.app.data.remote.dto.DinoComparisonResponse
import com.twinview.app.imaging.core.OcrRunStatus
import com.twinview.app.imaging.core.CaptureRecord
import com.twinview.app.imaging.core.CaptureSource
import com.twinview.app.imaging.core.CaptureStatus
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.QualityVerdict
import com.twinview.app.imaging.core.StepStatus
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.collectWhileStarted
import com.twinview.app.ui.common.applySystemBarPadding
import com.twinview.app.ui.common.toMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

data class CaptureUiState(
    val sessionId: String = "",
    val kind: PhotoKind = PhotoKind.FULL_MACHINE,
    val captures: List<CaptureRecord> = emptyList(),
    val processing: Int = 0,
    val syncing: Boolean = false,
    val identifying: Boolean = false,
    val identificationFailed: Boolean = false,
    val serverSessionId: String? = null,

    // DINOv2 comparison state
    val selectedCaptureIds: Set<String> = emptySet(),
    val dinoComparing: Boolean = false
) {
    val hasNameplateText
        get() = captures.any { it.ocr?.status == OcrRunStatus.DONE }
}

sealed interface CaptureMessage {
    data class Text(val text: String) : CaptureMessage
    data class Error(val error: AppError) : CaptureMessage
    data class Identified(val reply: MachineIdentificationReply) : CaptureMessage
    data class DinoCompared(val response: DinoComparisonResponse) : CaptureMessage
}

class MachineCaptureViewModel(
    private val store: CaptureStore,
    private val processor: CaptureProcessor,
    private val sync: RecognitionSync,
    private val dinoRepository: DinoRepository,
    private val handle: SavedStateHandle
) : ViewModel() {

    private val launchSessionId =
        handle.get<String>(MachineCaptureFragment.ARG_SESSION)
            ?.let { runCatching { UUID.fromString(it).toString() }.getOrNull() }
            ?: UUID.randomUUID().toString().also {
                handle[MachineCaptureFragment.ARG_SESSION] = it
            }

    private val _state =
        MutableStateFlow(CaptureUiState(sessionId = launchSessionId))

    val state: StateFlow<CaptureUiState> = _state.asStateFlow()

    private val _messages = Channel<CaptureMessage>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                store.openSession(launchSessionId)
            }

            val list = withContext(Dispatchers.IO) {
                store.listCaptures(id)
            }

            val server = withContext(Dispatchers.IO) {
                store.readServerSessionId(id)
            }

            if (_state.value.sessionId.isBlank() ||
                _state.value.sessionId == id
            ) {
                val current = _state.value
                val captures =
                    (list + current.captures)
                        .distinctBy { it.id }
                        .sortedBy { it.createdAt }

                _state.value = current.copy(
                    sessionId = id,
                    captures = captures,
                    serverSessionId = server ?: current.serverSessionId
                )
            }
        }
    }

    private suspend fun say(text: String) {
        _messages.send(CaptureMessage.Text(text))
    }

    fun setKind(kind: PhotoKind) {
        _state.value = _state.value.copy(kind = kind)
    }

    // DINOv2: select or deselect a capture.
    fun setCompareSelection(id: String, checked: Boolean) {
        val current = _state.value
        val selected = current.selectedCaptureIds.toMutableSet()

        if (checked) {
            if (id !in selected && selected.size >= 2) {
                viewModelScope.launch {
                    say("You can select only two images for comparison.")
                }
                return
            }
            selected.add(id)
        } else {
            selected.remove(id)
        }

        _state.value = current.copy(
            selectedCaptureIds = selected
        )
    }

    // DINOv2: compare the two selected original images.
    fun compareSelectedImages() {
        val current = _state.value

        if (current.selectedCaptureIds.size != 2) {
            viewModelScope.launch {
                say("Please select exactly two images.")
            }
            return
        }

        if (current.dinoComparing || current.processing > 0) return

        val selectedRecords = current.captures.filter {
            it.id in current.selectedCaptureIds
        }

        if (selectedRecords.size != 2) {
            viewModelScope.launch {
                say("The selected images are no longer available.")
            }
            return
        }

        viewModelScope.launch {
            _state.value = _state.value.copy(dinoComparing = true)

            try {
                val firstFile = withContext(Dispatchers.IO) {
                    store.originalFile(
                        selectedRecords[0].sessionId,
                        selectedRecords[0]
                    )
                }

                val secondFile = withContext(Dispatchers.IO) {
                    store.originalFile(
                        selectedRecords[1].sessionId,
                        selectedRecords[1]
                    )
                }

                val result = dinoRepository.compareImages(
                    image1 = firstFile,
                    image2 = secondFile
                )

                result.fold(
                    onSuccess = { response ->
                        if (response.success) {
                            _messages.send(
                                CaptureMessage.DinoCompared(response)
                            )
                        } else {
                            say("DINOv2 comparison was not successful.")
                        }
                    },
                    onFailure = { error ->
                        Log.e(
                            "DINOv2",
                            "Image comparison failed",
                            error
                        )
                        say(
                            "DINOv2 comparison failed: " +
                                    (error.message ?: "Unknown error")
                        )
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.e("DINOv2", "Comparison error", error)
                say(
                    "Could not compare images: " +
                            (error.message ?: "Unknown error")
                )
            } finally {
                _state.value = _state.value.copy(
                    dinoComparing = false
                )
            }
        }
    }

    fun addPhotos(uris: List<Uri>, source: CaptureSource) {
        if (uris.isEmpty()) return

        val kind = _state.value.kind

        viewModelScope.launch {
            val session = _state.value.sessionId.ifEmpty {
                withContext(Dispatchers.IO) {
                    store.currentSessionId()
                }
            }

            if (_state.value.sessionId.isBlank()) {
                _state.value = _state.value.copy(sessionId = session)
            }

            if (_state.value.sessionId != session) return@launch

            _state.value = _state.value.copy(
                processing = _state.value.processing + uris.size
            )

            for (uri in uris) {
                when (val r = processor.ingest(session, uri, kind, source)) {
                    is IngestResult.Stored -> {
                        if (_state.value.sessionId == session) {
                            _state.value = _state.value.copy(
                                captures = _state.value.captures + r.record
                            )
                        }

                        if (r.record.status == CaptureStatus.PROCESSING_FAILED) {
                            say("Photo kept, but it could not be processed: ${r.record.error}")
                        } else if (
                            r.record.assessment?.verdict == QualityVerdict.RETAKE
                        ) {
                            say("Quality too low for recognition - please take another photo.")
                        } else if (
                            r.record.ocr?.status == OcrRunStatus.FAILED
                        ) {
                            say("Photo kept, but its text could not be read: ${r.record.ocr.error}")
                        }
                    }

                    is IngestResult.Rejected -> say(r.reason)
                }

                if (_state.value.sessionId == session) {
                    _state.value = _state.value.copy(
                        processing = (_state.value.processing - 1)
                            .coerceAtLeast(0)
                    )
                }
            }
        }
    }

    fun delete(record: CaptureRecord) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                store.deleteCapture(record.sessionId, record.id)
            }

            if (ok) {
                val current = _state.value
                _state.value = current.copy(
                    captures = current.captures.filterNot {
                        it.id == record.id
                    },
                    selectedCaptureIds =
                        current.selectedCaptureIds - record.id
                )
            }
        }
    }

    fun readText(record: CaptureRecord) {
        viewModelScope.launch {
            _state.value = _state.value.copy(
                processing = _state.value.processing + 1
            )

            val updated = processor.readText(record)

            _state.value = _state.value.copy(
                processing = _state.value.processing - 1,
                captures = _state.value.captures.map {
                    if (it.id == updated.id) updated else it
                }
            )

            val ocr = updated.ocr

            say(
                if (ocr?.status == OcrRunStatus.DONE) {
                    "Read ${ocr.lineCount} line(s) of text."
                } else {
                    "Text could not be read: ${ocr?.error}"
                }
            )
        }
    }

    suspend fun prepareNameplateReview(): String? {
        val initial = _state.value

        val knownSession = initial.sessionId.ifBlank {
            initial.captures.lastOrNull()?.sessionId.orEmpty()
        }

        val session = knownSession.ifBlank {
            withContext(Dispatchers.IO) {
                store.currentSessionId()
            }
        }

        val captures = withContext(Dispatchers.IO) {
            store.listCaptures(session)
        }

        if (session.isBlank() || captures.isEmpty()) return null

        val current = initial.copy(
            sessionId = session,
            captures = captures
        )

        _state.value = current

        if (current.hasNameplateText || current.processing > 0) {
            return session
        }

        val candidate =
            current.captures.lastOrNull {
                it.kind == PhotoKind.NAMEPLATE
            } ?: current.captures.last()

        _state.value = current.copy(
            processing = current.processing + 1
        )

        val updated = runCatching {
            processor.readText(candidate)
        }.getOrNull()

        val latest = _state.value

        _state.value = latest.copy(
            processing = (latest.processing - 1).coerceAtLeast(0),
            captures = updated?.let { result ->
                latest.captures.map {
                    if (it.id == result.id) result else it
                }
            } ?: latest.captures
        )

        return session
    }

    fun saveToServer() {
        val sessionId = _state.value.sessionId

        if (
            sessionId.isBlank() ||
            _state.value.syncing ||
            _state.value.captures.isEmpty()
        ) return

        viewModelScope.launch {
            _state.value = _state.value.copy(syncing = true)

            when (val r = sync.sync(sessionId)) {
                is AppResult.Success -> {
                    if (_state.value.sessionId == sessionId) {
                        _state.value = _state.value.copy(
                            syncing = false,
                            serverSessionId = r.data.id
                        )
                    }

                    say(
                        "Saved ${_state.value.captures.size} photo(s) to your private recognition storage. No asset was created."
                    )
                }

                is AppResult.Failure -> {
                    if (_state.value.sessionId == sessionId) {
                        _state.value = _state.value.copy(syncing = false)
                    }

                    _messages.send(CaptureMessage.Error(r.error))
                }
            }
        }
    }

    fun identifyMachine() {
        val current = _state.value

        if (
            current.sessionId.isBlank() ||
            current.identifying ||
            current.processing > 0 ||
            current.captures.isEmpty()
        ) return

        val sessionId = current.sessionId

        viewModelScope.launch {
            _state.value = _state.value.copy(
                identifying = true,
                identificationFailed = false
            )

            when (val r = sync.identify(sessionId)) {
                is AppResult.Success -> {
                    if (_state.value.sessionId == sessionId) {
                        _state.value = _state.value.copy(
                            identifying = false,
                            serverSessionId = r.data.sessionId
                        )

                        _messages.send(
                            CaptureMessage.Identified(r.data)
                        )
                    }
                }

                is AppResult.Failure -> {
                    if (_state.value.sessionId == sessionId) {
                        _state.value = _state.value.copy(
                            identifying = false,
                            identificationFailed = true
                        )
                    }

                    _messages.send(CaptureMessage.Error(r.error))
                }
            }
        }
    }

    fun newMachine() {
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) {
                store.newSession()
            }

            handle[MachineCaptureFragment.ARG_SESSION] = id

            _state.value = _state.value.copy(
                sessionId = id,
                captures = emptyList(),
                processing = 0,
                syncing = false,
                identifying = false,
                identificationFailed = false,
                serverSessionId = null,
                selectedCaptureIds = emptySet(),
                dinoComparing = false
            )
        }
    }

    fun originalFile(r: CaptureRecord): File =
        store.originalFile(r.sessionId, r)

    fun processedFile(r: CaptureRecord): File? =
        store.processedFile(r.sessionId, r)
}

class MachineCaptureFragment : Fragment() {

    private var _b: FragmentMachineCaptureBinding? = null
    private val b get() = _b!!

    private val vm by appViewModels { c, h ->
        MachineCaptureViewModel(
            c.captureStore,
            c.captureProcessor,
            c.recognitionSync,
            c.dinoRepository,
            h
        )
    }

    private var pendingCapture: Uri? = null

    private val pickImages =
        registerForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK)
        ) { uris ->
            vm.addPhotos(uris, CaptureSource.GALLERY)
        }

    private val takePicture =
        registerForActivityResult(
            ActivityResultContracts.TakePicture()
        ) { ok ->
            val uri = pendingCapture
            pendingCapture = null

            if (ok && uri != null) {
                vm.addPhotos(listOf(uri), CaptureSource.CAMERA)
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentMachineCaptureBinding.inflate(
            inflater,
            container,
            false
        )
        return b.root
    }

    override fun onViewCreated(
        view: View,
        savedInstanceState: Bundle?
    ) {
        pendingCapture =
            savedInstanceState?.getString(KEY_CAPTURE)?.let(Uri::parse)

        b.root.applySystemBarPadding(top = false, bottom = true)

        val adapter = CaptureAdapter(
            vm = vm,
            onOpen = ::showDetails,
            onDelete = ::confirmDelete,
            onCompareToggle = { record, checked ->
                vm.setCompareSelection(record.id, checked)
            }
        )

        b.list.adapter = adapter

        b.kindGroup.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener

            vm.setKind(
                when (id) {
                    R.id.btnKindNameplate -> PhotoKind.NAMEPLATE
                    R.id.btnKindComponent -> PhotoKind.COMPONENT
                    else -> PhotoKind.FULL_MACHINE
                }
            )
        }

        b.btnCamera.setOnClickListener {
            capture()
        }

        b.btnGallery.setOnClickListener {
            pickImages.launch(
                PickVisualMediaRequest(
                    ActivityResultContracts.PickVisualMedia.ImageOnly
                )
            )
        }

        b.btnReviewNameplate.setOnClickListener {
            Log.i(REVIEW_LOG_TAG, "Review nameplate button clicked")

            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    val sessionId = vm.prepareNameplateReview()

                    if (sessionId.isNullOrBlank()) {
                        Log.w(
                            REVIEW_LOG_TAG,
                            "Review stopped: no local capture session was found"
                        )

                        Toast.makeText(
                            requireContext(),
                            R.string.capture_review_unavailable,
                            Toast.LENGTH_LONG
                        ).show()

                        return@launch
                    }

                    findNavController().navigate(
                        R.id.nameplateReviewFragment,
                        bundleOf(
                            NameplateReviewFragment.ARG_SESSION to sessionId
                        )
                    )

                    Log.i(REVIEW_LOG_TAG, "Navigated to nameplate review")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.e(
                        REVIEW_LOG_TAG,
                        "Could not open nameplate review",
                        error
                    )

                    Toast.makeText(
                        requireContext(),
                        R.string.capture_review_failed,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        b.btnSave.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.capture_save_title)
                .setMessage(R.string.capture_save_message)
                .setPositiveButton(R.string.capture_save) { _, _ ->
                    vm.saveToServer()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        // DINOv2 comparison button.
        b.btnCompareDino.setOnClickListener {
            vm.compareSelectedImages()
        }

        b.btnIdentifyMachine.setOnClickListener {
            val needsRetake = vm.state.value.captures.filter {
                it.status == CaptureStatus.PROCESSING_FAILED ||
                        it.assessment?.verdict == QualityVerdict.RETAKE
            }

            if (needsRetake.isEmpty()) {
                vm.identifyMachine()
            } else {
                val reasons = needsRetake.flatMap { record ->
                    if (record.status == CaptureStatus.PROCESSING_FAILED) {
                        listOf(getString(R.string.capture_failed_hint))
                    } else {
                        record.assessment?.blocking.orEmpty()
                            .map { it.retakeHint }
                    }
                }.distinct().joinToString(" ")

                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.capture_quality_attention_title)
                    .setMessage(
                        getString(
                            R.string.capture_quality_attention_message,
                            needsRetake.size,
                            reasons
                        )
                    )
                    .setNegativeButton(
                        R.string.capture_retake_action,
                        null
                    )
                    .setPositiveButton(
                        R.string.capture_continue_anyway
                    ) { _, _ ->
                        vm.identifyMachine()
                    }
                    .show()
            }
        }

        b.btnNewMachine.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.capture_new_machine)
                .setMessage(R.string.capture_new_machine_message)
                .setPositiveButton(R.string.capture_new_machine) { _, _ ->
                    vm.newMachine()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        collectWhileStarted(vm.state) { s ->

            val checkedId = when (s.kind) {
                PhotoKind.NAMEPLATE -> R.id.btnKindNameplate
                PhotoKind.COMPONENT -> R.id.btnKindComponent
                PhotoKind.FULL_MACHINE -> R.id.btnKindMachine
            }

            if (b.kindGroup.checkedButtonId != checkedId) {
                b.kindGroup.check(checkedId)
            }

            b.progress.visibility =
                if (s.processing > 0) View.VISIBLE else View.GONE

            b.tvProcessing.visibility = b.progress.visibility
            b.tvProcessing.text =
                getString(R.string.capture_processing, s.processing)

            b.tvEmpty.visibility =
                if (s.captures.isEmpty() && s.processing == 0) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

            val retakes = s.captures.count {
                it.assessment?.verdict == QualityVerdict.RETAKE ||
                        it.status == CaptureStatus.PROCESSING_FAILED
            }

            val warningCount = s.captures.count {
                it.assessment?.warnings?.isNotEmpty() == true
            }

            b.tvSummary.text = getString(
                R.string.capture_summary,
                s.captures.size,
                retakes,
                warningCount
            )

            b.tvSummary.visibility =
                if (s.captures.isEmpty()) View.GONE else View.VISIBLE

            adapter.submitList(s.captures)
            adapter.updateSelectedIds(s.selectedCaptureIds)

            b.actionsRow.visibility =
                if (s.captures.isEmpty()) View.GONE else View.VISIBLE

            b.btnReviewNameplate.isEnabled =
                s.captures.isNotEmpty() && s.processing == 0

            b.btnSave.isEnabled =
                !s.syncing && s.processing == 0

            b.btnSave.setText(
                if (s.syncing) {
                    R.string.capture_saving
                } else if (s.serverSessionId != null) {
                    R.string.capture_save_again
                } else {
                    R.string.capture_save
                }
            )

            // DINOv2 button is enabled only after selecting two images.
            b.btnCompareDino.isEnabled =
                s.selectedCaptureIds.size == 2 &&
                        !s.dinoComparing &&
                        s.processing == 0

            b.btnCompareDino.text =
                if (s.dinoComparing) {
                    "Comparing images..."
                } else {
                    "Compare with DINOv2 (${s.selectedCaptureIds.size}/2)"
                }

            b.btnIdentifyMachine.isEnabled =
                s.captures.isNotEmpty() &&
                        s.processing == 0 &&
                        !s.syncing &&
                        !s.identifying

            b.btnIdentifyMachine.setText(
                when {
                    s.identifying -> R.string.capture_identifying
                    s.identificationFailed ->
                        R.string.capture_retry_identification
                    else -> R.string.capture_identify_machine
                }
            )
        }

        collectWhileStarted(vm.messages) { msg ->

            when (msg) {
                is CaptureMessage.DinoCompared -> {
                    showDinoResult(msg.response)
                }

                is CaptureMessage.Identified -> {
                    val nav = findNavController()
                    val previous = nav.previousBackStackEntry

                    if (
                        previous?.destination?.id ==
                        R.id.assetEditFragment
                    ) {
                        previous.savedStateHandle[
                            KEY_RECOGNITION_SESSION
                        ] = msg.reply.sessionId

                        previous.savedStateHandle[
                            KEY_RECOGNITION_RESULT
                        ] = msg.reply.resultJson

                        nav.popBackStack()
                    } else {
                        nav.navigate(
                            R.id.assetEditFragment,
                            bundleOf(
                                KEY_RECOGNITION_SESSION to msg.reply.sessionId,
                                KEY_RECOGNITION_RESULT to msg.reply.resultJson
                            )
                        )
                    }
                }

                is CaptureMessage.Error -> {
                    Toast.makeText(
                        requireContext(),
                        msg.error.toMessage(requireContext()),
                        Toast.LENGTH_LONG
                    ).show()
                }

                is CaptureMessage.Text -> {
                    Toast.makeText(
                        requireContext(),
                        msg.text,
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showDinoResult(response: DinoComparisonResponse) {
        val message = buildString {
            appendLine("Similarity: ${"%.2f".format(response.similarityPercentage)}%")
            appendLine()
            appendLine("Cosine score: ${"%.4f".format(response.similarityScore)}")
            appendLine()
            appendLine("Processing device: ${response.device}")
            appendLine()
            append(response.message)
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("DINOv2 Comparison Result")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingCapture?.let {
            outState.putString(KEY_CAPTURE, it.toString())
        }
    }

    private fun capture() {
        val dir = File(requireContext().cacheDir, "captures")
            .apply { mkdirs() }

        val file = File.createTempFile(
            "machine_",
            ".jpg",
            dir
        )

        val uri = FileProvider.getUriForFile(
            requireContext(),
            "${requireContext().packageName}.fileprovider",
            file
        )

        pendingCapture = uri

        try {
            takePicture.launch(uri)
        } catch (_: Exception) {
            pendingCapture = null

            Toast.makeText(
                requireContext(),
                R.string.capture_no_camera,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun confirmDelete(r: CaptureRecord) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.capture_delete_title)
            .setMessage(R.string.capture_delete_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                vm.delete(r)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showDetails(r: CaptureRecord) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(
                getString(
                    R.string.capture_details_title,
                    kindLabel(r.kind)
                )
            )
            .setMessage(describe(r))
            .setPositiveButton(R.string.close, null)
            .apply {
                if (r.kind != PhotoKind.FULL_MACHINE) {
                    setNeutralButton(
                        if (r.ocr == null) {
                            R.string.capture_read_text
                        } else {
                            R.string.capture_read_again
                        }
                    ) { _, _ ->
                        vm.readText(r)
                    }
                }
            }
            .show()
    }

    private fun describe(r: CaptureRecord): String = buildString {
        appendLine("Status: ${r.status.name.lowercase(Locale.US)}")
        r.error?.let { appendLine("Error: $it") }

        appendLine(
            "Original: ${r.original.width}x${r.original.height}, " +
                    "${r.original.sizeBytes / 1024} KB, ${r.original.mimeType}"
        )

        appendLine("SHA-256: ${r.original.sha256.take(16)}...")

        r.processed?.let {
            appendLine(
                "Processed: ${it.width}x${it.height}, " +
                        "${it.sizeBytes / 1024} KB (stored separately)"
            )
        }

        r.metrics?.let { m ->
            appendLine()
            appendLine("Quality metrics")
            appendLine("  sharpness (Laplacian var): ${"%.1f".format(m.sharpness)}")
            appendLine(
                "  brightness mean / std: " +
                        "${"%.1f".format(m.meanLuma)} / ${"%.1f".format(m.lumaStdDev)}"
            )
            appendLine(
                "  highlight clip: ${"%.1f".format(m.highlightClip * 100)}%, " +
                        "shadow clip: ${"%.1f".format(m.shadowClip * 100)}%"
            )
            appendLine("  edge density: ${"%.3f".format(m.edgeDensity)}")
        }

        r.assessment?.let { a ->
            appendLine("Verdict: ${a.verdict.name.lowercase(Locale.US)}")
            a.issues.forEach {
                appendLine("  - ${it.name.lowercase(Locale.US)}: ${it.retakeHint}")
            }
        }

        r.ocr?.let { o ->
            appendLine()
            append(
                "Text (OCR): ${o.status.name.lowercase(Locale.US)}, " +
                        "${o.lineCount} line(s), ${o.durationMs} ms, " +
                        "${o.engine} on ${o.imageVariant.name.lowercase(Locale.US)} image"
            )
            o.error?.let { append(" - $it") }
            appendLine()
        }

        appendLine()
        appendLine("Pipeline ${r.pipeline.version} (${r.pipeline.fingerprint})")

        r.pipeline.steps.forEach {
            append("  ${it.name}: ${it.status.name.lowercase(Locale.US)}")
            if (it.durationMs > 0) append(" (${it.durationMs} ms)")
            it.detail?.let { detail -> append(" - $detail") }
            appendLine()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }

    companion object {
        const val ARG_SESSION = "captureSessionId"
        const val REVIEW_LOG_TAG = "MachineCaptureReview"
        const val KEY_CAPTURE = "pending_machine_capture"
        const val KEY_RECOGNITION_SESSION = "recognitionSessionId"
        const val KEY_RECOGNITION_RESULT = "recognitionResultJson"
        const val MAX_PICK = 10
    }
}

internal fun kindLabel(kind: PhotoKind) = when (kind) {
    PhotoKind.FULL_MACHINE -> "Full machine"
    PhotoKind.NAMEPLATE -> "Nameplate"
    PhotoKind.COMPONENT -> "Component"
}

private class CaptureAdapter(
    private val vm: MachineCaptureViewModel,
    private val onOpen: (CaptureRecord) -> Unit,
    private val onDelete: (CaptureRecord) -> Unit,
    private val onCompareToggle: (CaptureRecord, Boolean) -> Unit
) : ListAdapter<CaptureRecord, CaptureAdapter.Holder>(Diff) {

    private var selectedIds: Set<String> = emptySet()

    class Holder(
        val b: ItemCaptureBinding
    ) : RecyclerView.ViewHolder(b.root)

    fun updateSelectedIds(ids: Set<String>) {
        if (selectedIds != ids) {
            selectedIds = ids
            notifyDataSetChanged()
        }
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int
    ) = Holder(
        ItemCaptureBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
    )

    override fun onBindViewHolder(
        h: Holder,
        position: Int
    ) {
        val r = getItem(position)
        val ctx = h.b.root.context

        h.b.ivOriginal.load(vm.originalFile(r)) {
            crossfade(true)
        }

        val processed = vm.processedFile(r)

        if (processed != null && processed.exists()) {
            h.b.ivProcessed.load(processed) {
                crossfade(true)
            }
        } else {
            h.b.ivProcessed.setImageResource(R.drawable.ic_image)
        }

        h.b.tvKind.text = kindLabel(r.kind)

        val (label, color) = when {
            r.status == CaptureStatus.PROCESSING_FAILED ->
                R.string.capture_verdict_failed to R.color.tv_status_bad

            r.assessment?.verdict == QualityVerdict.GOOD ->
                R.string.capture_verdict_good to R.color.tv_status_ok

            r.assessment?.verdict == QualityVerdict.USABLE ->
                R.string.capture_verdict_usable to R.color.tv_status_warn

            r.assessment?.verdict == QualityVerdict.RETAKE ->
                R.string.capture_verdict_retake to R.color.tv_status_bad

            else ->
                R.string.capture_verdict_unassessed to R.color.tv_status_warn
        }

        h.b.tvVerdict.setText(label)
        h.b.tvVerdict.setTextColor(
            ContextCompat.getColor(ctx, color)
        )

        val assessment = r.assessment

        h.b.tvIssues.text = when {
            r.status == CaptureStatus.PROCESSING_FAILED ->
                ctx.getString(R.string.capture_failed_hint)

            assessment == null ->
                ctx.getString(R.string.capture_quality_unavailable)

            assessment.issues.isEmpty() ->
                ctx.getString(R.string.capture_no_issues)

            else -> buildList {
                if (assessment.blocking.isNotEmpty()) {
                    add(
                        ctx.getString(
                            R.string.capture_quality_blocking,
                            assessment.blocking.joinToString("; ") {
                                it.retakeHint
                            }
                        )
                    )
                }

                if (assessment.warnings.isNotEmpty()) {
                    add(
                        ctx.getString(
                            R.string.capture_quality_warning,
                            assessment.warnings.joinToString("; ") {
                                it.retakeHint
                            }
                        )
                    )
                }
            }.joinToString("\n")
        }

        val applied = r.pipeline.steps.count {
            it.status == StepStatus.APPLIED
        }

        h.b.tvMeta.text = ctx.getString(
            R.string.capture_meta,
            r.pipeline.version,
            r.original.width,
            r.original.height,
            r.metrics?.sharpness ?: 0.0,
            applied
        )

        val ocr = r.ocr

        h.b.tvOcr.visibility =
            if (ocr == null) View.GONE else View.VISIBLE

        if (ocr != null) {
            h.b.tvOcr.text =
                if (ocr.status == OcrRunStatus.DONE) {
                    ctx.getString(
                        R.string.capture_ocr_done,
                        ocr.lineCount
                    )
                } else {
                    ctx.getString(R.string.capture_ocr_failed)
                }

            h.b.tvOcr.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (
                        ocr.status == OcrRunStatus.DONE &&
                        ocr.lineCount > 0
                    ) {
                        R.color.tv_status_ok
                    } else {
                        R.color.tv_status_warn
                    }
                )
            )
        }

        // Prevent recycled checkbox states from being applied to the wrong photo.
        h.b.cbCompare.setOnCheckedChangeListener(null)
        h.b.cbCompare.isChecked = r.id in selectedIds

        h.b.cbCompare.setOnCheckedChangeListener { _, checked ->
            onCompareToggle(r, checked)
        }

        h.b.root.setOnClickListener {
            onOpen(r)
        }

        h.b.btnDelete.setOnClickListener {
            onDelete(r)
        }
    }

    private object Diff :
        DiffUtil.ItemCallback<CaptureRecord>() {

        override fun areItemsTheSame(
            old: CaptureRecord,
            new: CaptureRecord
        ) = old.id == new.id

        override fun areContentsTheSame(
            old: CaptureRecord,
            new: CaptureRecord
        ) = old == new
    }
}
