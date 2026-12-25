package com.twinview.app.imaging.android

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.twinview.app.imaging.core.BoundingBox
import com.twinview.app.imaging.core.OcrBlock
import com.twinview.app.imaging.core.OcrElement
import com.twinview.app.imaging.core.OcrImageVariant
import com.twinview.app.imaging.core.OcrLine
import com.twinview.app.imaging.core.OcrResult
import com.twinview.app.imaging.core.PhotoKind
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.Instant
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Reads text from a photo. Implementations run on-device; nothing is sent over the network. */
interface OcrEngine {
    val id: String
    suspend fun recognize(bitmap: Bitmap, sourceImageId: String, kind: PhotoKind, variant: OcrImageVariant): OcrResult
}

/**
 * Google ML Kit Text Recognition v2, Latin script, BUNDLED model (com.google.mlkit:text-recognition):
 * the model ships inside the app, so it works offline and never waits for a download.
 * Standalone ML Kit SDK - no Firebase project or configuration.
 */
class MlKitOcrEngine : OcrEngine {
    override val id: String = ENGINE_ID

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override suspend fun recognize(bitmap: Bitmap, sourceImageId: String, kind: PhotoKind, variant: OcrImageVariant): OcrResult {
        val started = System.nanoTime()
        val text: Text = suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }
        return OcrResult(
            engine = ENGINE_ID,
            engineVersion = ENGINE_VERSION,
            sourceImageId = sourceImageId,
            sourceKind = kind,
            imageVariant = variant,
            imageWidth = bitmap.width,
            imageHeight = bitmap.height,
            fullText = text.text,
            blocks = text.textBlocks.map { b ->
                OcrBlock(
                    text = b.text,
                    box = b.boundingBox.toBox(),
                    lines = b.lines.map { l ->
                        OcrLine(
                            text = l.text,
                            confidence = l.confidence.takeIf { it > 0f },
                            box = l.boundingBox.toBox(),
                            angle = l.angle,
                            elements = l.elements.map { e -> OcrElement(e.text, e.confidence.takeIf { it > 0f }, e.boundingBox.toBox()) },
                        )
                    },
                )
            },
            durationMs = (System.nanoTime() - started) / 1_000_000,
            createdAt = Instant.now().toString(),
        )
    }

    private fun Rect?.toBox(): BoundingBox? = this?.let { BoundingBox(it.left, it.top, it.right, it.bottom) }

    companion object {
        const val ENGINE_ID = "mlkit-text-latin"
        /** Keep in sync with libs.versions.toml (mlkitTextRecognition). */
        const val ENGINE_VERSION = "16.0.1"
        const val ENGINE_LABEL = "ocr:$ENGINE_ID-$ENGINE_VERSION"
    }
}
