package com.twinview.app.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.twinview.app.core.logging.Logger
import com.twinview.app.imaging.android.CaptureProcessor
import com.twinview.app.imaging.android.CaptureStore
import com.twinview.app.imaging.android.IngestResult
import com.twinview.app.imaging.android.OpenCvPipeline
import com.twinview.app.imaging.android.OpenCvRuntime
import com.twinview.app.imaging.android.PipelineConfigLoader
import com.twinview.app.imaging.core.CaptureSource
import com.twinview.app.imaging.core.CaptureStatus
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.PipelineConfig
import com.twinview.app.imaging.core.QualityEvaluator
import com.twinview.app.imaging.core.QualityIssue
import com.twinview.app.imaging.core.QualityVerdict
import com.twinview.app.imaging.core.StepStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs

/** Runs the real OpenCV pipeline on synthetic images with known properties (no camera needed). */
@RunWith(AndroidJUnit4::class)
class ImagingPipelineInstrumentedTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val cfg = PipelineConfig()
    private val pipeline = OpenCvPipeline(cfg)
    private lateinit var tmp: File

    private val quietLogger = object : Logger {
        override fun d(tag: String, message: String) {}
        override fun i(tag: String, message: String) {}
        override fun w(tag: String, message: String, t: Throwable?) {}
        override fun e(tag: String, message: String, t: Throwable?) {}
    }

    @Before fun setUp() {
        assertTrue("OpenCV native library must load", OpenCvRuntime.ensureLoaded())
        tmp = File(ctx.cacheDir, "imaging-test-${System.nanoTime()}").apply { mkdirs() }
    }

    @After fun tearDown() { tmp.deleteRecursively() }

    // ---- synthetic images ---------------------------------------------------------------------

    private fun plate(w: Int, h: Int, bg: Int = Color.rgb(225, 225, 220), ink: Int = Color.rgb(20, 20, 20), rotateDeg: Float = 0f): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bg)
        c.save()
        c.rotate(rotateDeg, w / 2f, h / 2f)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = h / 22f; isFakeBoldText = true }
        val rule = Paint().apply { color = ink; strokeWidth = 4f }
        var y = h * 0.12f
        val lines = listOf("3~ MOTOR  TYPE IE3-132M", "400 V  50 Hz  7.5 kW", "1460 RPM  IP55  CL F", "SN 2025-118843  15.2 A")
        while (y < h * 0.9f) {
            c.drawLine(w * 0.08f, y, w * 0.92f, y, rule)
            c.drawText(lines[((y / h) * 7).toInt() % lines.size], w * 0.1f, y + h / 14f, text)
            y += h / 9f
        }
        c.restore()
        return bmp
    }

    private fun blurred(src: Bitmap): Bitmap =
        Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(src, src.width / 24, src.height / 24, true), src.width, src.height, true)

    private fun hash(b: Bitmap): String {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val md = MessageDigest.getInstance("SHA-256")
        px.forEach { md.update((it ushr 24).toByte()); md.update((it ushr 16).toByte()); md.update((it ushr 8).toByte()); md.update(it.toByte()) }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- pipeline -----------------------------------------------------------------------------

    @Test fun sharpPhotoPassesAndInputIsNotModified() {
        val src = plate(2400, 1600)
        val before = hash(src)
        val out = pipeline.process(src, PhotoKind.FULL_MACHINE, src.width, src.height)
        assertNotNull(out.processed)
        assertEquals("input bitmap must be untouched", before, hash(src))
        val m = out.metrics!!
        assertTrue("sharpness ${m.sharpness}", m.sharpness > cfg.quality.minSharpness)
        assertFalse(QualityEvaluator.evaluate(m, PhotoKind.FULL_MACHINE, cfg).verdict == QualityVerdict.RETAKE)
        assertTrue("resized to max edge", maxOf(out.processed!!.width, out.processed!!.height) <= cfg.maxLongEdgePx)
        for (name in listOf("resize", "quality_metrics", "denoise", "clahe", "sharpen")) {
            assertEquals(name, StepStatus.APPLIED, out.steps.first { it.name == name }.status)
        }
    }

    @Test fun blurredPhotoNeedsRetake() {
        val src = blurred(plate(2400, 1600))
        val out = pipeline.process(src, PhotoKind.NAMEPLATE, src.width, src.height)
        val a = QualityEvaluator.evaluate(out.metrics!!, PhotoKind.NAMEPLATE, cfg)
        assertEquals(QualityVerdict.RETAKE, a.verdict)
        assertTrue(a.blocking.toString(), QualityIssue.BLURRY in a.blocking)
    }

    @Test fun darkPhotoNeedsRetake() {
        val src = plate(2000, 1500, bg = Color.rgb(12, 12, 12), ink = Color.rgb(30, 30, 30))
        val out = pipeline.process(src, PhotoKind.FULL_MACHINE, src.width, src.height)
        val a = QualityEvaluator.evaluate(out.metrics!!, PhotoKind.FULL_MACHINE, cfg)
        assertTrue(a.blocking.toString(), QualityIssue.TOO_DARK in a.blocking)
    }

    @Test fun perspectiveCorrectionStraightensAPlate() {
        // A 1200x600 plate drawn in perspective on a dark background.
        val plateBmp = plate(1200, 600)
        val scene = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888)
        val c = Canvas(scene)
        c.drawColor(Color.rgb(50, 55, 60))
        val m = Matrix()
        m.setPolyToPoly(
            floatArrayOf(0f, 0f, 1200f, 0f, 1200f, 600f, 0f, 600f), 0,
            floatArrayOf(380f, 300f, 1650f, 420f, 1580f, 1150f, 300f, 1040f), 0, 4,
        )
        c.drawBitmap(plateBmp, m, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        val out = pipeline.process(scene, PhotoKind.NAMEPLATE, scene.width, scene.height)
        val step = out.steps.first { it.name == "perspective_correction" }
        assertEquals(step.detail, StepStatus.APPLIED, step.status)
        val p = out.processed!!
        val ratio = p.width.toDouble() / p.height
        assertTrue("aspect $ratio (${p.width}x${p.height})", ratio in 1.6..2.4)
        assertEquals(StepStatus.SKIPPED, out.steps.first { it.name == "rotation_correction" }.status)
    }

    @Test fun rotationCorrectionMeasuresSkew() {
        val src = plate(2400, 1600, rotateDeg = 8f) // drawn rotated 8 degrees clockwise
        val out = pipeline.process(src, PhotoKind.NAMEPLATE, src.width, src.height)
        val step = out.steps.first { it.name == "rotation_correction" }
        assertEquals(step.detail, StepStatus.APPLIED, step.status)
        val angle = Regex("rotated (-?[0-9.]+)").find(step.detail!!)!!.groupValues[1].toDouble()
        assertTrue("measured $angle", abs(angle - 8.0) < 1.5)
    }

    @Test fun shippedConfigLoads() {
        assertEquals(PipelineConfig(), PipelineConfigLoader.load(ctx))
    }

    // ---- storage + graceful failure ------------------------------------------------------------

    private fun processor(store: CaptureStore) = CaptureProcessor(ctx, store, cfg, quietLogger)

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test fun originalIsStoredByteForByteAndProcessedSeparately() = runBlocking {
        val jpg = File(tmp, "in.jpg")
        jpg.outputStream().use { plate(2400, 1600).compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val store = CaptureStore(File(tmp, "store"))
        val session = store.newSession()
        val r = processor(store).ingest(session, Uri.fromFile(jpg), PhotoKind.NAMEPLATE, CaptureSource.GALLERY)
        val rec = (r as IngestResult.Stored).record
        assertEquals(CaptureStatus.PROCESSED, rec.status)
        val original = store.originalFile(session, rec)
        assertEquals(sha(jpg), rec.original.sha256)
        assertEquals(sha(jpg), sha(original))
        assertFalse("original must be read-only", original.canWrite())
        val processed = store.processedFile(session, rec)!!
        assertTrue(processed.exists())
        assertFalse(processed.path == original.path)
        assertEquals(cfg.version, rec.pipeline.version)
        assertEquals(cfg.fingerprint(), rec.pipeline.fingerprint)
        assertNotNull(rec.metrics)
        assertTrue(File(store.captureDir(session, rec.id), CaptureStore.RECORD).exists())
        // Read back from capture.json. Gson returns numeric step parameters as Double (1 -> 1.0),
        // so compare everything except the free-form parameter maps, then the steps themselves.
        val loaded = store.listCaptures(session).single()
        assertEquals(rec.copy(pipeline = loaded.pipeline), loaded)
        assertEquals(rec.pipeline.steps.map { it.name to it.status }, loaded.pipeline.steps.map { it.name to it.status })
        assertEquals(rec.pipeline.version to rec.pipeline.fingerprint, loaded.pipeline.version to loaded.pipeline.fingerprint)
        try {
            store.writeOriginal(store.captureDir(session, rec.id), ByteArrayInputStream(byteArrayOf(1, 2, 3)), "jpg", 1000)
            fail("an original must never be overwritten")
        } catch (_: CaptureStore.OriginalExistsException) { }
        assertEquals(sha(jpg), sha(original))
    }

    @Test fun nonImageIsRejectedAndNothingIsStored() = runBlocking {
        val txt = File(tmp, "notes.jpg").apply { writeText("not really an image") }
        val store = CaptureStore(File(tmp, "store"))
        val session = store.newSession()
        val r = processor(store).ingest(session, Uri.fromFile(txt), PhotoKind.FULL_MACHINE, CaptureSource.GALLERY)
        assertTrue(r is IngestResult.Rejected)
        assertTrue(store.listCaptures(session).isEmpty())
    }

    @Test fun corruptImageKeepsOriginalAndReportsFailure() = runBlocking {
        val bad = File(tmp, "broken.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(4096) { 7 }) }
        val store = CaptureStore(File(tmp, "store"))
        val session = store.newSession()
        val rec = (processor(store).ingest(session, Uri.fromFile(bad), PhotoKind.COMPONENT, CaptureSource.CAMERA) as IngestResult.Stored).record
        assertEquals(CaptureStatus.PROCESSING_FAILED, rec.status)
        assertNotNull(rec.error)
        assertEquals(sha(bad), sha(store.originalFile(session, rec)))
    }

    @Test fun deleteRemovesOnlyThatCapture() = runBlocking {
        val jpg = File(tmp, "in.jpg")
        jpg.outputStream().use { plate(1600, 1200).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val store = CaptureStore(File(tmp, "store"))
        val session = store.newSession()
        val p = processor(store)
        val a = (p.ingest(session, Uri.fromFile(jpg), PhotoKind.FULL_MACHINE, CaptureSource.GALLERY) as IngestResult.Stored).record
        val b = (p.ingest(session, Uri.fromFile(jpg), PhotoKind.COMPONENT, CaptureSource.GALLERY) as IngestResult.Stored).record
        assertTrue(store.deleteCapture(session, a.id))
        assertEquals(listOf(b.id), store.listCaptures(session).map { it.id })
    }
}
