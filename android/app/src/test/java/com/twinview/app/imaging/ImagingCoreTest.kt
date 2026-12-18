package com.twinview.app.imaging

import com.google.gson.Gson
import com.twinview.app.imaging.core.CaptureRecord
import com.twinview.app.imaging.core.CaptureSource
import com.twinview.app.imaging.core.CaptureStatus
import com.twinview.app.imaging.core.Geometry
import com.twinview.app.imaging.core.Geometry.Pt
import com.twinview.app.imaging.core.ImageValidation
import com.twinview.app.imaging.core.OriginalImageInfo
import com.twinview.app.imaging.core.PhotoKind
import com.twinview.app.imaging.core.PipelineConfig
import com.twinview.app.imaging.core.PipelineInfo
import com.twinview.app.imaging.core.ProcessingStep
import com.twinview.app.imaging.core.QualityEvaluator
import com.twinview.app.imaging.core.QualityIssue
import com.twinview.app.imaging.core.QualityMetrics
import com.twinview.app.imaging.core.QualityVerdict
import com.twinview.app.imaging.core.StepStatus
import com.twinview.app.imaging.core.ValidationParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class PipelineConfigTest {
    private fun assetFile(): File = listOf("src/main/assets/imaging/pipeline_config.json", "app/src/main/assets/imaging/pipeline_config.json")
        .map(::File).first { it.exists() }

    @Test fun shippedConfigMatchesBuiltInDefaults() {
        val cfg = PipelineConfig.fromJson(assetFile().readText())
        assertEquals(PipelineConfig(), cfg)
        assertEquals(PipelineConfig.DEFAULT_VERSION, cfg.version)
    }

    @Test fun fingerprintIsStableAndTracksParameters() {
        val a = PipelineConfig()
        assertEquals(a.fingerprint(), PipelineConfig().fingerprint())
        assertNotEquals(a.fingerprint(), a.copy(clahe = a.clahe.copy(clipLimit = 3.0)).fingerprint())
        assertEquals(16, a.fingerprint().length)
    }

    @Test fun partialJsonKeepsDefaultsForMissingFields() {
        val cfg = PipelineConfig.fromJson("""{"version":"tv-img-test","clahe":{"clipLimit":3.0}}""")
        assertEquals("tv-img-test", cfg.version)
        assertEquals(3.0, cfg.clahe.clipLimit, 0.0)
        assertEquals(8, cfg.clahe.tileGrid)          // nested default kept
        assertTrue(cfg.clahe.enabled)
        assertEquals(2048, cfg.maxLongEdgePx)        // top-level default kept
        assertEquals(listOf(PhotoKind.NAMEPLATE), cfg.perspective.kinds)
    }

    @Test fun kindsParseFromWireNames() {
        val cfg = PipelineConfig.fromJson("""{"crop":{"kinds":["nameplate","component"]}}""")
        assertEquals(listOf(PhotoKind.NAMEPLATE, PhotoKind.COMPONENT), cfg.crop.kinds)
    }

    @Test fun invalidValuesAreRejected() {
        for (bad in listOf("""{"jpegQuality":5}""", """{"clahe":{"tileGrid":1}}""", """{"version":""}""", """{"maxLongEdgePx":10000}""")) {
            try { PipelineConfig.fromJson(bad); fail("accepted $bad") } catch (_: IllegalArgumentException) { }
        }
    }
}

class ImageValidationTest {
    private val p = ValidationParams()
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0x10)
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0)
    private val webp = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)

    @Test fun sniffsByContent() {
        assertEquals(ImageValidation.Format.JPEG, ImageValidation.sniff(jpeg))
        assertEquals(ImageValidation.Format.PNG, ImageValidation.sniff(png))
        assertEquals(ImageValidation.Format.WEBP, ImageValidation.sniff(webp))
        assertNull(ImageValidation.sniff("GIF89a....".toByteArray()))
        assertNull(ImageValidation.sniff("%PDF-1.7".toByteArray()))
    }

    @Test fun rejectsEmptyTooLargeAndUnsupported() {
        assertEquals(ImageValidation.Reason.EMPTY, (ImageValidation.validateFile(ByteArray(0), -1, p) as ImageValidation.Result.Invalid).reason)
        assertEquals(ImageValidation.Reason.TOO_LARGE, (ImageValidation.validateFile(jpeg, p.maxFileBytes + 1, p) as ImageValidation.Result.Invalid).reason)
        assertEquals(ImageValidation.Reason.UNSUPPORTED_TYPE, (ImageValidation.validateFile("hello".toByteArray(), 5, p) as ImageValidation.Result.Invalid).reason)
        assertEquals(ImageValidation.Result.Valid(ImageValidation.Format.JPEG), ImageValidation.validateFile(jpeg, -1, p))
    }

    @Test fun dimensionCheck() {
        assertNull(ImageValidation.validateDimensions(1920, 1080, p))
        assertEquals(ImageValidation.Reason.TOO_SMALL, ImageValidation.validateDimensions(640, 480, p)?.reason)
    }
}

class QualityEvaluatorTest {
    private val cfg = PipelineConfig()
    private val good = QualityMetrics(4000, 3000, sharpness = 400.0, meanLuma = 120.0, lumaStdDev = 55.0, highlightClip = 0.005, shadowClip = 0.01, edgeDensity = 0.08)

    private fun eval(m: QualityMetrics, kind: PhotoKind = PhotoKind.FULL_MACHINE) = QualityEvaluator.evaluate(m, kind, cfg)

    @Test fun goodPhoto() {
        val a = eval(good)
        assertEquals(QualityVerdict.GOOD, a.verdict)
        assertTrue(a.issues.isEmpty())
        assertEquals(cfg.version, a.thresholdsVersion)
    }

    @Test fun blurryNeedsRetake() {
        val a = eval(good.copy(sharpness = 20.0))
        assertEquals(QualityVerdict.RETAKE, a.verdict)
        assertTrue(QualityIssue.BLURRY in a.blocking)
    }

    @Test fun slightlySoftIsUsableWithWarning() {
        val a = eval(good.copy(sharpness = 70.0))
        assertEquals(QualityVerdict.USABLE, a.verdict)
        assertEquals(listOf(QualityIssue.SLIGHTLY_BLURRY), a.warnings)
    }

    @Test fun nameplatesNeedMoreDetail() {
        assertEquals(QualityVerdict.GOOD, eval(good.copy(sharpness = 200.0)).verdict)
        assertTrue(QualityIssue.BLURRY in eval(good.copy(sharpness = 100.0), PhotoKind.NAMEPLATE).blocking)
        assertTrue(QualityIssue.LOW_DETAIL in eval(good.copy(edgeDensity = 0.005), PhotoKind.NAMEPLATE).blocking)
        assertEquals(QualityVerdict.GOOD, eval(good.copy(edgeDensity = 0.005)).verdict) // not required for machines
    }

    @Test fun exposureProblems() {
        assertTrue(QualityIssue.TOO_DARK in eval(good.copy(meanLuma = 20.0)).blocking)
        assertTrue(QualityIssue.TOO_BRIGHT in eval(good.copy(meanLuma = 240.0)).warnings)
        assertTrue(QualityIssue.GLARE in eval(good.copy(highlightClip = 0.2)).warnings)
        assertTrue(QualityIssue.SOME_GLARE in eval(good.copy(highlightClip = 0.05)).warnings)
        assertTrue(QualityIssue.CRUSHED_SHADOWS in eval(good.copy(shadowClip = 0.5)).warnings)
        assertEquals(QualityVerdict.USABLE, eval(good.copy(meanLuma = 230.0, highlightClip = 0.25)).verdict)
        assertTrue(QualityIssue.GLARE in eval(good.copy(meanLuma = 230.0, highlightClip = 0.25)).warnings)
        assertEquals(QualityVerdict.RETAKE, eval(good.copy(sharpness = 20.0, highlightClip = 0.25)).verdict)
    }

    @Test fun lowContrastBlocksOnlyNameplates() {
        val flat = good.copy(lumaStdDev = 10.0)
        assertEquals(QualityVerdict.USABLE, eval(flat).verdict)
        assertEquals(QualityVerdict.RETAKE, eval(flat, PhotoKind.NAMEPLATE).verdict)
    }

    @Test fun tooSmallOriginal() {
        assertTrue(QualityIssue.TOO_SMALL in eval(good.copy(width = 640, height = 480)).blocking)
    }
}

class GeometryTest {
    @Test fun ordersCornersRegardlessOfInputOrder() {
        val tl = Pt(10.0, 12.0); val tr = Pt(210.0, 20.0); val br = Pt(205.0, 120.0); val bl = Pt(5.0, 110.0)
        for (perm in listOf(listOf(br, tl, bl, tr), listOf(bl, br, tr, tl), listOf(tr, bl, tl, br))) {
            assertEquals(listOf(tl, tr, br, bl), Geometry.orderCorners(perm))
        }
    }

    @Test fun warpSizeUsesLongerOppositeEdges() {
        val (w, h) = Geometry.warpSize(listOf(Pt(0.0, 0.0), Pt(300.0, 0.0), Pt(280.0, 100.0), Pt(20.0, 100.0)))
        assertEquals(300, w)
        assertEquals(102, h) // sqrt(20^2 + 100^2) = 101.98
    }

    @Test fun shoelaceArea() = assertEquals(200.0 * 100.0, Geometry.area(listOf(Pt(0.0, 0.0), Pt(200.0, 0.0), Pt(200.0, 100.0), Pt(0.0, 100.0))), 1e-9)

    @Test fun segmentAnglesAreNormalised() {
        assertEquals(0.0, Geometry.segmentAngleDeg(0.0, 0.0, 10.0, 0.0), 1e-9)
        assertEquals(45.0, Geometry.segmentAngleDeg(0.0, 0.0, 10.0, 10.0), 1e-9)   // down to the right
        assertEquals(45.0, Geometry.segmentAngleDeg(10.0, 10.0, 0.0, 0.0), 1e-9)   // same line reversed
        assertEquals(-30.0, Geometry.segmentAngleDeg(0.0, 0.0, 10.0, -10.0 * Math.tan(Math.toRadians(30.0))), 1e-9)
    }

    @Test fun skewIsMedianOfNearHorizontalLinesWithEnoughEvidence() {
        assertEquals(8.0, Geometry.dominantSkewDeg(listOf(7.5, 8.0, 8.5, 89.0, -85.0), 20.0, 3)!!, 1e-9)
        assertEquals(7.75, Geometry.dominantSkewDeg(listOf(7.5, 8.0, 7.0, 9.0), 20.0, 3)!!, 1e-9)
        assertNull(Geometry.dominantSkewDeg(listOf(8.0, 80.0, 85.0), 20.0, 3))
    }

    @Test fun histogramPercentilesAndStretch() {
        val hist = DoubleArray(256).also { for (i in 50..200) it[i] = 1.0 }
        assertEquals(51, Geometry.histogramPercentile(hist, 1.0))
        assertEquals(199, Geometry.histogramPercentile(hist, 99.0))
        val (alpha, beta) = Geometry.stretch(50, 200, 2.5)
        assertEquals(1.7, alpha, 1e-9)
        assertEquals(-85.0, beta, 1e-9)
        assertEquals(2.5, Geometry.stretch(100, 120, 2.5).first, 1e-9) // gain capped
        assertEquals(1.0 to 0.0, Geometry.stretch(10, 10, 2.5))
    }
}

class CaptureRecordJsonTest {
    @Test fun roundTripsWithStableWireNames() {
        val rec = CaptureRecord(
            id = "c1", sessionId = "s1", kind = PhotoKind.NAMEPLATE, source = CaptureSource.CAMERA,
            createdAt = "2026-12-09T05:00:00Z", status = CaptureStatus.PROCESSED,
            original = OriginalImageInfo("original.jpg", "image/jpeg", 123, "ab".repeat(32), 4000, 3000),
            pipeline = PipelineInfo("tv-img-1.0.0", "0123456789abcdef", listOf(ProcessingStep("clahe", StepStatus.APPLIED, mapOf("clipLimit" to 2.0)))),
        )
        val json = Gson().toJson(rec)
        assertTrue(json.contains("\"kind\":\"nameplate\""))
        assertTrue(json.contains("\"status\":\"processed\""))
        assertTrue(json.contains("\"twinview.capture-labels.v1\""))
        val back = Gson().fromJson(json, CaptureRecord::class.java)
        assertEquals(rec.copy(pipeline = back.pipeline), back) // step params come back as Map<String, Any?>
        assertNull(back.training.confirmedAssetId)
        assertTrue(back.training.kindConfirmedByUser)
    }
}
