package com.twinview.app.imaging.android

import android.graphics.Bitmap
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.twinview.app.imaging.core.CaptureRecord
import com.twinview.app.imaging.core.NameplateReview
import com.twinview.app.imaging.core.OcrResult
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * App-private, on-device storage for recognition photos (Milestone 1: nothing is uploaded).
 *
 * Layout: `<root>/machine_captures/<sessionId>/<captureId>/`
 *   - `original.<ext>`  byte-for-byte copy of what the user picked or shot; written once, read-only,
 *                       never overwritten. Removed only by [deleteCapture] (explicit user action).
 *   - `processed.jpg`   output of the OpenCV pipeline, stored separately.
 *   - `capture.json`    [CaptureRecord]: metrics, steps, pipeline version, training labels.
 */
class CaptureStore(rootDir: File, private val gson: Gson = defaultGson) {
    private val root = File(rootDir, DIR).apply { mkdirs() }
    private val currentFile = File(root, "current_session")

    class TooLargeException(val limitBytes: Long) : IOException("File exceeds $limitBytes bytes")
    class OriginalExistsException(path: String) : IOException("Original already stored at $path; refusing to overwrite")

    data class StoredOriginal(val file: File, val sizeBytes: Long, val sha256: String)

    fun currentSessionId(): String =
        currentFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() } ?: newSession()

    fun newSession(): String {
        val id = UUID.randomUUID().toString()
        openSession(id)
        writeAtomic(currentFile, id.toByteArray())
        return id
    }

    /** Opens only the caller-supplied UUID session without changing the legacy current-session pointer. */
    fun openSession(sessionId: String): String {
        val id = UUID.fromString(sessionId).toString()
        File(root, id).mkdirs()
        return id
    }

    fun newCaptureDir(sessionId: String): Pair<String, File> {
        val id = UUID.randomUUID().toString()
        return id to File(File(root, sessionId), id).apply { mkdirs() }
    }

    /** Streams [input] to `original.<ext>`, hashing it and enforcing [maxBytes]. Never overwrites. */
    fun writeOriginal(dir: File, input: InputStream, extension: String, maxBytes: Long): StoredOriginal {
        dir.listFiles()?.firstOrNull { it.name.startsWith("original.") }?.let { throw OriginalExistsException(it.path) }
        val target = File(dir, "original.$extension")
        val part = File(dir, "original.$extension.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            input.use { inp ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw TooLargeException(maxBytes)
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
            if (!part.renameTo(target)) throw IOException("Could not finalise ${target.name}")
            target.setWritable(false, false) // read-only: the original must not be modified in place
            return StoredOriginal(target, total, digest.digest().joinToString("") { "%02x".format(it) })
        } finally {
            if (part.exists()) part.delete()
        }
    }

    fun writeProcessed(dir: File, bitmap: Bitmap, jpegQuality: Int): File {
        val f = File(dir, PROCESSED)
        val tmp = File(dir, "$PROCESSED.part")
        FileOutputStream(tmp).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)) { "JPEG encoding failed" }
            out.fd.sync()
        }
        if (!tmp.renameTo(f)) throw IOException("Could not finalise $PROCESSED")
        return f
    }

    fun writeRecord(dir: File, record: CaptureRecord) =
        writeAtomic(File(dir, RECORD), gson.toJson(record).toByteArray(Charsets.UTF_8))

    fun listCaptures(sessionId: String): List<CaptureRecord> =
        File(root, sessionId).listFiles { f -> f.isDirectory }.orEmpty()
            .mapNotNull { dir -> readRecord(dir) }
            .sortedBy { it.createdAt }

    fun captureDir(sessionId: String, captureId: String) = File(File(root, sessionId), captureId)

    fun originalFile(sessionId: String, record: CaptureRecord) = File(captureDir(sessionId, record.id), record.original.fileName)
    fun processedFile(sessionId: String, record: CaptureRecord) = record.processed?.let { File(captureDir(sessionId, record.id), it.fileName) }

    // ---- OCR (Milestone 2) ------------------------------------------------------------------

    /** Raw OCR of one photo, stored next to it as `ocr.json` (never inside the original). */
    fun writeOcr(sessionId: String, captureId: String, result: OcrResult) =
        writeAtomic(File(captureDir(sessionId, captureId), OCR), gson.toJson(result).toByteArray(Charsets.UTF_8))

    fun readOcr(sessionId: String, captureId: String): OcrResult? = readJson(File(captureDir(sessionId, captureId), OCR))

    fun updateRecord(record: CaptureRecord) = writeRecord(captureDir(record.sessionId, record.id), record)

    /** The user's nameplate review for a session (kept apart from what OCR extracted). */
    fun writeReview(sessionId: String, review: NameplateReview) =
        writeAtomic(File(File(root, sessionId), REVIEW), gson.toJson(review).toByteArray(Charsets.UTF_8))

    fun readReview(sessionId: String): NameplateReview? = readJson(File(File(root, sessionId), REVIEW))

    /** Server id of this session once uploaded (Milestone 3), so later syncs reuse the same row. */
    fun writeServerSessionId(sessionId: String, serverId: String) =
        writeAtomic(File(File(root, sessionId), SERVER_ID), serverId.toByteArray())

    fun readServerSessionId(sessionId: String): String? =
        File(File(root, sessionId), SERVER_ID).takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }

    private inline fun <reified T> readJson(f: File): T? = try {
        f.takeIf { it.exists() }?.readText()?.let { gson.fromJson(it, T::class.java) }
    } catch (_: Exception) {
        null
    }

    /** The only way originals are removed: an explicit, user-confirmed delete of one capture. */
    fun deleteCapture(sessionId: String, captureId: String): Boolean {
        val dir = captureDir(sessionId, captureId)
        if (!dir.exists()) return false
        require(dir.parentFile?.parentFile?.canonicalPath == root.canonicalPath) { "Refusing to delete outside the capture store" }
        return dir.deleteRecursively()
    }

    private fun readRecord(dir: File): CaptureRecord? = try {
        File(dir, RECORD).takeIf { it.exists() }?.readText()?.let { gson.fromJson(it, CaptureRecord::class.java) }
    } catch (_: Exception) {
        null
    }

    private fun writeAtomic(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, "${f.name}.part")
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        if (!tmp.renameTo(f)) {
            f.delete()
            if (!tmp.renameTo(f)) throw IOException("Could not write ${f.name}")
        }
    }

    companion object {
        const val DIR = "machine_captures"
        const val PROCESSED = "processed.jpg"
        const val RECORD = "capture.json"
        const val OCR = "ocr.json"
        const val REVIEW = "nameplate_review.json"
        const val SERVER_ID = "server_session_id"
        val defaultGson: Gson = GsonBuilder().serializeNulls().create()
    }
}
