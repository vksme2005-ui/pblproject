
package com.twinview.app.ui.recognition
import android.security.NetworkSecurityPolicy
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.lifecycleScope
import coil.load
import com.twinview.app.data.remote.dto.DinoComparisonResponse
import com.twinview.app.databinding.FragmentDinoComparisonBinding
import com.twinview.app.domain.repository.DinoRepository
import com.twinview.app.ui.common.appViewModels
import com.twinview.app.ui.common.collectWhileStarted
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

// ---------------------------------------------------------
// UI STATE
// ---------------------------------------------------------

data class DinoComparisonUiState(
    val loading: Boolean = false,
    val response: DinoComparisonResponse? = null,
    val error: String? = null
)

// ---------------------------------------------------------
// VIEWMODEL
// ---------------------------------------------------------

class DinoComparisonViewModel(
    private val repository: DinoRepository
) : ViewModel() {

    private val _state = MutableStateFlow(DinoComparisonUiState())
    val state: StateFlow<DinoComparisonUiState> = _state.asStateFlow()

    fun compareImages(image1: File, image2: File) {
        if (_state.value.loading) return

        viewModelScope.launch {
            _state.value = DinoComparisonUiState(loading = true)

            val result = repository.compareImages(image1, image2)

            result.fold(
                onSuccess = { response ->
                    if (response.success) {
                        _state.value = DinoComparisonUiState(
                            loading = false,
                            response = response
                        )
                    } else {
                        _state.value = DinoComparisonUiState(
                            loading = false,
                            error = response.message
                        )
                    }
                },
                onFailure = { error ->
                    _state.value = DinoComparisonUiState(
                        loading = false,
                        error = error.localizedMessage
                            ?: "Image comparison failed"
                    )
                }
            )
        }
    }

    fun showError(message: String) {
        _state.value = DinoComparisonUiState(error = message)
    }
}

// ---------------------------------------------------------
// FRAGMENT
// ---------------------------------------------------------

class DinoComparisonFragment : Fragment() {

    private var _b: FragmentDinoComparisonBinding? = null
    private val b get() = _b!!

    private val vm by appViewModels { c, _ ->
        DinoComparisonViewModel(c.dinoRepository)
    }

    private var image1Uri: Uri? = null
    private var image2Uri: Uri? = null

    // Select first image.
    private val pickImage1 =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                image1Uri = uri
                b.ivImage1.load(uri)
                updateCompareButton()
            }
        }

    // Select second image.
    private val pickImage2 =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                image2Uri = uri
                b.ivImage2.load(uri)
                updateCompareButton()
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _b = FragmentDinoComparisonBinding.inflate(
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
        super.onViewCreated(view, savedInstanceState)

        b.resultCard.visibility = View.GONE
        b.progress.visibility = View.GONE
        b.tvStatus.text = ""

        // First image selection.
        b.btnSelectImage1.setOnClickListener {
            pickImage1.launch(
                PickVisualMediaRequest(
                    ActivityResultContracts.PickVisualMedia.ImageOnly
                )
            )
        }

        // Second image selection.
        b.btnSelectImage2.setOnClickListener {
            pickImage2.launch(
                PickVisualMediaRequest(
                    ActivityResultContracts.PickVisualMedia.ImageOnly
                )
            )
        }

        // Compare button.
        b.btnCompare.setOnClickListener {
            compareSelectedImages()
        }

        // Observe comparison state.
        collectWhileStarted(vm.state) { state ->

            b.progress.visibility =
                if (state.loading) View.VISIBLE else View.GONE

            b.btnCompare.isEnabled =
                image1Uri != null &&
                        image2Uri != null &&
                        !state.loading

            if (state.loading) {
                b.tvStatus.text = "Comparing images using DINOv2..."
                b.resultCard.visibility = View.GONE
            }

            state.error?.let { error ->
                b.resultCard.visibility = View.GONE
                b.tvStatus.text = "Error: $error"
            }

            state.response?.let { response ->
                b.resultCard.visibility = View.VISIBLE
                b.tvStatus.text = "Comparison completed successfully"

                b.tvSimilarity.text =
                    "${response.similarityPercentage}%"

                b.tvScore.text =
                    "Similarity score: ${response.similarityScore}"

                b.tvDevice.text =
                    "Processing device: ${response.device}"

                b.tvMessage.text = response.message
            }
        }
    }

    // ---------------------------------------------------------
    // COMPARE SELECTED IMAGES
    // ---------------------------------------------------------

    private fun compareSelectedImages() {

        val uri1 = image1Uri
        val uri2 = image2Uri

        if (uri1 == null || uri2 == null) {
            b.tvStatus.text = "Please select both images."
            return
        }

        b.resultCard.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {

            try {
                b.btnCompare.isEnabled = false
                b.tvStatus.text = "Preparing images..."

                val files = withContext(Dispatchers.IO) {
                    val file1 = convertToJpeg(uri1, "image1")
                    val file2 = convertToJpeg(uri2, "image2")
                    Pair(file1, file2)
                }

// Check Android HTTP permission
                val allowed = android.security.NetworkSecurityPolicy
                    .getInstance()
                    .isCleartextTrafficPermitted("127.0.0.1")

                android.util.Log.d(
                    "DINO_NETWORK",
                    "Cleartext allowed: $allowed"
                )

                vm.compareImages(
                    image1 = files.first,
                    image2 = files.second
                )
            } catch (error: Exception) {
                b.tvStatus.text =
                    "Image preparation failed: ${error.localizedMessage}"

                updateCompareButton()
            }
        }
    }

    // ---------------------------------------------------------
    // CONVERT GALLERY IMAGE TO JPEG
    // ---------------------------------------------------------

    private fun convertToJpeg(
        uri: Uri,
        prefix: String
    ): File {

        val resolver = requireContext().contentResolver

        // First read image dimensions.
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }

        resolver.openInputStream(uri).use { stream ->
            requireNotNull(stream) {
                "Cannot open selected image"
            }
            BitmapFactory.decodeStream(stream, null, bounds)
        }

        require(bounds.outWidth > 0 && bounds.outHeight > 0) {
            "Selected file is not a valid image"
        }

        // Reduce memory usage for large images.
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateSampleSize(
                bounds.outWidth,
                bounds.outHeight,
                1600
            )
        }

        val bitmap = resolver.openInputStream(uri).use { stream ->
            requireNotNull(stream) {
                "Cannot read selected image"
            }
            BitmapFactory.decodeStream(stream, null, options)
        } ?: throw IllegalArgumentException("Could not decode image")

        try {
            val maxEdge = 1600

            val scale = minOf(
                1f,
                maxEdge.toFloat() / maxOf(bitmap.width, bitmap.height)
            )

            val outputBitmap =
                if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (bitmap.width * scale).toInt().coerceAtLeast(1),
                        (bitmap.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    bitmap
                }

            try {
                val outputFile = File.createTempFile(
                    "${prefix}_",
                    ".jpg",
                    requireContext().cacheDir
                )

                FileOutputStream(outputFile).use { output ->
                    val saved = outputBitmap.compress(
                        Bitmap.CompressFormat.JPEG,
                        90,
                        output
                    )

                    check(saved) {
                        "Could not convert image to JPEG"
                    }
                }

                return outputFile

            } finally {
                if (outputBitmap !== bitmap) {
                    outputBitmap.recycle()
                }
            }

        } finally {
            bitmap.recycle()
        }
    }

    private fun calculateSampleSize(
        width: Int,
        height: Int,
        maxEdge: Int
    ): Int {

        var sampleSize = 1
        val largestEdge = maxOf(width, height)

        while (largestEdge / (sampleSize * 2) >= maxEdge) {
            sampleSize *= 2
        }

        return sampleSize
    }

    private fun updateCompareButton() {
        if (_b == null) return

        b.btnCompare.isEnabled =
            image1Uri != null &&
                    image2Uri != null &&
                    !vm.state.value.loading
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _b = null
    }
}
