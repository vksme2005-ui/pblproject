package com.twinview.app.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.twinview.app.core.logging.Logger
import com.twinview.app.imaging.android.CaptureProcessor
import com.twinview.app.imaging.android.CaptureStore
import com.twinview.app.imaging.android.IngestResult
import com.twinview.app.imaging.android.MlKitOcrEngine
import com.twinview.app.imaging.android.NameplateService
import com.twinview.app.imaging.android.OpenCvRuntime
import com.twinview.app.imaging.core.CaptureSource
import com.twinview.app.imaging.core.FieldStatus
import com.twinview.app.imaging.core.NameplateField
import com.twinview.app.imaging.core.NameplateParser
import com.twinview.app.imaging.core.NameplateReading
import com.twinview.app.imaging.core.OcrImageVariant
import com.twinview.app.imaging.core.OcrRunStatus
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.PipelineConfig
import com.twinview.app.imaging.core.NameplateReviewLogic
import com.twinview.app.imaging.core.ReviewDecision
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Milestone 2 on a real device/emulator: ML Kit (bundled model) reads synthetic, Canvas-drawn
 * nameplates and the parser turns the text into fields. Synthetic plates only - no real user data.
 * Each reading is logged under tag TV-OCR as evidence.
 */
@RunWith(AndroidJUnit4::class)
class OcrInstrumentedTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = MlKitOcrEngine()
    private val parser = NameplateParser()
    private lateinit var tmp: File

    private val quietLogger = object : Logger {
        override fun d(tag: String, message: String) {}
        override fun i(tag: String, message: String) {}
        override fun w(tag: String, message: String, t: Throwable?) {}
        override fun e(tag: String, message: String, t: Throwable?) {}
    }

    @Before fun setUp() { tmp = File(ctx.cacheDir, "ocr-test-${System.nanoTime()}").apply { mkdirs() } }
    @After fun tearDown() { tmp.deleteRecursively() }

    private fun plate(lines: List<String>, w: Int = 1400, textSize: Float = 52f): Bitmap {
        val lineH = (textSize * 1.6f).toInt()
        val bmp = Bitmap.createBitmap(w, 80 + lineH * lines.size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(228, 228, 222))
        val border = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.DKGRAY }
        c.drawRect(12f, 12f, w - 12f, bmp.height - 12f, border)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; this.textSize = textSize; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        lines.forEachIndexed { i, s -> c.drawText(s, 48f, 40f + lineH * (i + 1), p) }
        return bmp
    }

    private fun read(id: String, lines: List<String>): NameplateReading = runBlocking {
        val bmp = plate(lines)
        val ocr = engine.recognize(bmp, id, PhotoKind.NAMEPLATE, OcrImageVariant.PROCESSED)
        bmp.recycle()
        Log.i(TAG, "[$id] OCR ${ocr.lines.size} lines in ${ocr.durationMs} ms: ${ocr.fullText.replace('\n', '|')}")
        parser.parse(listOf(ocr), emptySet()).also { r ->
            r.fields.filter { it.status != FieldStatus.NOT_FOUND }.forEach {
                Log.i(TAG, "[$id] ${it.field.wire} = ${it.value} ${it.unit.orEmpty()} (${it.status.name.lowercase()}, conf=${it.confidence}, raw='${it.rawText}')")
            }
            Log.i(TAG, "[$id] missing: ${r.fields.filter { it.status == FieldStatus.NOT_FOUND }.joinToString { it.field.wire }}")
        }
    }

    private fun NameplateReading.v(f: NameplateField) = field(f).value

    @Test fun iecMotorPlateIsReadAndParsed() {
        val r = read("iec", listOf(
            "SIEMENS",
            "3~ MOT. 1LE1003-1DB23-4AA4",
            "No. N1234567890",
            "400 V  50 Hz  7.5 kW",
            "14.6 A  cos phi 0.83",
            "1460 rpm  IP55  Th.Cl. F",
            "IE3 91.0%",
        ))
        assertEquals("400", r.v(NameplateField.VOLTAGE))
        assertEquals("50", r.v(NameplateField.FREQUENCY))
        assertEquals("7.5", r.v(NameplateField.POWER_KW))
        assertEquals("1460", r.v(NameplateField.SPEED_RPM))
        assertEquals("IP55", r.v(NameplateField.IP_RATING))
        assertEquals("IE3", r.v(NameplateField.EFFICIENCY_CLASS))
        assertEquals("Siemens", r.v(NameplateField.BRAND).let { it?.lowercase()?.replaceFirstChar(Char::uppercase) })
        assertTrue("every value is OCR-sourced", r.fields.all { it.source.name == "OCR" })
    }

    @Test fun nemaStylePlateIsReadAndParsed() {
        val r = read("nema", listOf(
            "MODEL EM3615T  SER 7F21A0093",
            "HP 5  VOLTS 230/460  AMPS 13.4/6.7",
            "RPM 1750  HZ 60  PH 3",
            "INSUL CLASS F  NEMA NOM EFF 89.5",
        ))
        assertEquals("5", r.v(NameplateField.POWER_HP))
        assertEquals("1750", r.v(NameplateField.SPEED_RPM))
        assertEquals("60", r.v(NameplateField.FREQUENCY))
        assertEquals("3", r.v(NameplateField.PHASES))
        assertNotNull(r.v(NameplateField.MODEL_NUMBER))
    }

    @Test fun blankImageGivesNoFieldsAndNoInventedValues() {
        val r = runBlocking {
            val bmp = Bitmap.createBitmap(800, 500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            engine.recognize(bmp, "blank", PhotoKind.NAMEPLATE, OcrImageVariant.PROCESSED).also { bmp.recycle() }
        }
        assertEquals("", r.fullText.trim())
        assertTrue(parser.parse(listOf(r), emptySet()).fields.all { it.status == FieldStatus.NOT_FOUND })
    }

    /** Full Milestone 1+2 path: ingest -> OpenCV -> quality -> OCR on the processed copy -> parse. */
    @Test fun nameplateCaptureIsReadAutomaticallyButMachinePhotoIsNot() = runBlocking {
        assertTrue(OpenCvRuntime.ensureLoaded())
        val store = CaptureStore(File(tmp, "store"))
        val processor = CaptureProcessor(ctx, store, PipelineConfig(), quietLogger, engine)
        val session = store.newSession()
        val jpg = File(tmp, "plate.jpg")
        plate(listOf("ABB  M3BP 160MLA 4", "400 V 50 Hz 11 kW", "21.5 A  1465 r/min", "IP55  IE3")).let { b ->
            jpg.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }; b.recycle()
        }
        val nameplate = (processor.ingest(session, Uri.fromFile(jpg), PhotoKind.NAMEPLATE, CaptureSource.GALLERY) as IngestResult.Stored).record
        assertEquals(OcrRunStatus.DONE, nameplate.ocr?.status)
        assertEquals(OcrImageVariant.PROCESSED, nameplate.ocr?.imageVariant)
        assertTrue((nameplate.ocr?.lineCount ?: 0) >= 3)
        assertNotNull(store.readOcr(session, nameplate.id))

        val machine = (processor.ingest(session, Uri.fromFile(jpg), PhotoKind.FULL_MACHINE, CaptureSource.GALLERY) as IngestResult.Stored).record
        assertEquals(null, machine.ocr)

        val reading = NameplateService(store).reading(session)
        Log.i(TAG, "[pipeline] ${reading.fields.filter { it.status != FieldStatus.NOT_FOUND }.joinToString { "${it.field.wire}=${it.value}" }}")
        assertEquals(listOf(nameplate.id), reading.sourceImageIds)
        assertEquals("400", reading.v(NameplateField.VOLTAGE))
        assertEquals("11", reading.v(NameplateField.POWER_KW))
        // The original photo is untouched by OCR.
        assertEquals(jpg.length(), store.originalFile(session, nameplate).length())
    }

    /** Saving a review must never change the stored OCR or the parsed OCR reading. */
    @Test fun reviewIsStoredSeparatelyAndLeavesOcrUntouched() = runBlocking<Unit> {
        assertTrue(OpenCvRuntime.ensureLoaded())
        val store = CaptureStore(File(tmp, "store"))
        val processor = CaptureProcessor(ctx, store, PipelineConfig(), quietLogger, engine)
        val session = store.newSession()
        val jpg = File(tmp, "plate2.jpg")
        plate(listOf("ABB  M3BP 160MLA 4", "400 V 50 Hz 11 kW", "21.5 A  1465 r/min", "IP55  IE3")).let { b ->
            jpg.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }; b.recycle()
        }
        val rec = (processor.ingest(session, Uri.fromFile(jpg), PhotoKind.NAMEPLATE, CaptureSource.GALLERY) as IngestResult.Stored).record
        val gson = Gson()
        val ocrBefore = File(store.captureDir(session, rec.id), "ocr.json").readBytes()
        val service = NameplateService(store)
        val before = service.reading(session)
        val voltage = before.field(NameplateField.VOLTAGE)
        val power = before.field(NameplateField.POWER_KW)
        val serial = before.field(NameplateField.SERIAL_NUMBER)
        val now = "2026-12-09T00:00:00Z"
        val review = service.saveReview(session, listOfNotNull(
            NameplateReviewLogic.decide(voltage, "415", confirmed = true, now),   // corrected
            NameplateReviewLogic.decide(power, power.value.orEmpty(), confirmed = true, now), // confirmed
            NameplateReviewLogic.decide(serial, "TEST-SN-0001", confirmed = true, now),       // entered
        ))
        assertEquals(listOf(ReviewDecision.CORRECTED, ReviewDecision.CONFIRMED, ReviewDecision.ENTERED), review.fields.map { it.decision })
        assertEquals("400", review.fields[0].extractedValue)
        // OCR file byte-identical, and re-parsing gives the same OCR reading as before the review.
        assertTrue(ocrBefore.contentEquals(File(store.captureDir(session, rec.id), "ocr.json").readBytes()))
        assertEquals(gson.toJson(before), gson.toJson(service.reading(session)))
        assertEquals("400", service.reading(session).field(NameplateField.VOLTAGE).value)
        assertEquals(gson.toJson(review), gson.toJson(service.review(session)))
        Log.i(TAG, "[review] ${gson.toJson(review)}")
    }

    private companion object { const val TAG = "TV-OCR" }
}
