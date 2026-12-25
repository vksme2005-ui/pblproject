package com.twinview.app.ui.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max

data class CompressedImage(val jpeg: ByteArray, val width: Int, val height: Int)

/** Decodes a picked/captured image, applies EXIF rotation, downsizes and re-encodes as JPEG. */
object ImageCompressor {
    fun compress(context: Context, uri: Uri, maxEdgePx: Int, quality: Int = 85): CompressedImage {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decodeModern(context, uri, maxEdgePx)
        else decodeLegacy(context, uri, maxEdgePx)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        val result = CompressedImage(out.toByteArray(), bitmap.width, bitmap.height)
        bitmap.recycle()
        return result
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
    private fun decodeModern(context: Context, uri: Uri, maxEdgePx: Int): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val scale = maxEdgePx.toFloat() / max(w, h)
            if (scale < 1f) decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return bitmap
    }

    /** API 26-27: sample-size downscale (EXIF rotation is not applied on these versions). */
    private fun decodeLegacy(context: Context, uri: Uri, maxEdgePx: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdgePx) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw java.io.IOException("Unsupported image")
    }
}
