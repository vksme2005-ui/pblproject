package com.twinview.app.imaging

import com.google.gson.Gson
import com.twinview.app.imaging.core.BoundingBox
import com.twinview.app.imaging.core.FieldSource
import com.twinview.app.imaging.core.FieldStatus
import com.twinview.app.imaging.core.NameplateField
import com.twinview.app.imaging.core.NameplateField.*
import com.twinview.app.imaging.core.NameplateParser
import com.twinview.app.imaging.core.NameplateReading
import com.twinview.app.imaging.core.OcrBlock
import com.twinview.app.imaging.core.OcrImageVariant
import com.twinview.app.imaging.core.OcrLine
import com.twinview.app.imaging.core.OcrResult
import com.twinview.app.imaging.core.PhotoKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * All nameplates below are SYNTHETIC fixtures written for these tests. Brands appear only as text
 * on invented plates; none of the values describe real equipment.
 */
class NameplateParserTest {
    private val parser = NameplateParser(currentYear = 2026)

    private fun ocr(vararg lines: String, image: String = "img-1", conf: Float? = 0.95f) = OcrResult(
        engine = "test", engineVersion = "0", sourceImageId = image, sourceKind = PhotoKind.NAMEPLATE,
        imageVariant = OcrImageVariant.PROCESSED, imageWidth = 1000, imageHeight = 600,
        fullText = lines.joinToString("\n"),
        blocks = listOf(OcrBlock(lines.joinToString("\n"), null, lines.mapIndexed { i, t ->
            OcrLine(t, conf, BoundingBox(10, 10 + i * 40, 900, 40 + i * 40))
        })),
        createdAt = "2026-12-09T00:00:00Z",
    )

    private fun parse(vararg lines: String) = parser.parse(listOf(ocr(*lines)))
    private fun NameplateReading.v(f: NameplateField) = field(f).value
    private fun NameplateReading.s(f: NameplateField) = field(f).status

    // ---- formats -------------------------------------------------------------------------------

    @Test fun iecStyleMotorPlate() {
        val r = parse(
            "SIEMENS",
            "3~ MOTOR  TYPE 1LE1503-1CB23",
            "400/690 V  50 Hz  7.5 kW",
            "14.2/8.2 A  1460 rpm  cos φ 0.82",
            "IP55  INS CL F  IE3  S1",
            "SN 2025-118843  56 kg  Year 2025",
        )
        assertEquals("Siemens", r.v(BRAND))
        assertEquals("1LE1503-1CB23", r.v(MODEL_NUMBER))
        assertEquals("2025-118843", r.v(SERIAL_NUMBER))
        assertEquals("3~ MOTOR", r.v(DESIGNATION))
        assertEquals("400/690", r.v(VOLTAGE)); assertEquals("V", r.field(VOLTAGE).unit)
        assertEquals("50", r.v(FREQUENCY))
        assertEquals("7.5", r.v(POWER_KW)); assertEquals("kW", r.field(POWER_KW).unit)
        assertEquals("14.2/8.2", r.v(CURRENT))
        assertEquals("1460", r.v(SPEED_RPM))
        assertEquals("3", r.v(PHASES))
        assertEquals("0.82", r.v(POWER_FACTOR))
        assertEquals("IP55", r.v(IP_RATING))
        assertEquals("F", r.v(INSULATION_CLASS))
        assertEquals("IE3", r.v(EFFICIENCY_CLASS))
        assertEquals("56", r.v(WEIGHT))
        assertEquals("2025", r.v(YEAR))
        listOf(MODEL_NUMBER, SERIAL_NUMBER, VOLTAGE, POWER_KW, SPEED_RPM, IP_RATING).forEach {
            assertEquals(it.name, FieldStatus.EXTRACTED, r.s(it))
        }
    }

    @Test fun nemaStyleLabelledPlate() {
        val r = parse(
            "MANUFACTURER: ACME ROTATING MACHINES",
            "MODEL NO: AX-215T",
            "SERIAL NO.",
            "77-55120",
            "HP 10   VOLTS 230/460   AMPS 26/13",
            "RPM 1760   HZ 60   PH 3",
            "INSUL CLASS F   AMB 40°C   DUTY S1",
            "FRAME 215T",
        )
        assertEquals("ACME ROTATING MACHINES", r.v(MANUFACTURER))
        assertEquals(FieldStatus.EXTRACTED, r.s(MANUFACTURER))
        assertEquals("AX-215T", r.v(MODEL_NUMBER))
        assertEquals("77-55120", r.v(SERIAL_NUMBER))
        assertEquals(FieldStatus.UNCERTAIN, r.s(SERIAL_NUMBER)) // value came from the next line
        assertEquals("1760", r.v(SPEED_RPM))
        assertEquals("3", r.v(PHASES))
        assertEquals("F", r.v(INSULATION_CLASS))
        assertEquals("40", r.v(AMBIENT_TEMP))
        assertEquals("S1", r.v(DUTY))
        assertEquals("215T", r.v(FRAME))
    }

    // ---- units and formats ----------------------------------------------------------------------

    @Test fun powerVariants() {
        assertEquals("5.5", parse("5.5 kW").v(POWER_KW))
        assertEquals("5.5", parse("5,5 kW").v(POWER_KW))
        assertEquals("5.5", parse("5,5KW").v(POWER_KW))
        assertEquals("7.5", parse("7.5 HP").v(POWER_HP))
        assertEquals("7.5", parse("7.5HP").v(POWER_HP))
        val both = parse("7.5 kW / 10 HP")
        assertEquals("7.5", both.v(POWER_KW)); assertEquals("10", both.v(POWER_HP))
        assertNull(parse("12 kWh").v(POWER_KW)) // energy, not power
    }

    @Test fun voltageAndCurrent() {
        assertEquals("415", parse("415 V").v(VOLTAGE))
        assertEquals("415", parse("415V").v(VOLTAGE))
        assertEquals("220/240", parse("220-240V~").v(VOLTAGE))
        assertEquals("230", parse("230 VOLTS").v(VOLTAGE))
        assertEquals("15.2", parse("15.2 A").v(CURRENT))
        assertEquals("26/13", parse("26/13 AMPS").v(CURRENT))
    }

    @Test fun frequencyRpmPhase() {
        assertEquals("50", parse("50 Hz").v(FREQUENCY))
        assertEquals("60", parse("60HZ").v(FREQUENCY))
        assertEquals("1440", parse("1440 RPM").v(SPEED_RPM))
        assertEquals("1440", parse("1440 r/min").v(SPEED_RPM))
        assertEquals("1440", parse("1440 min-1").v(SPEED_RPM))
        assertEquals("3", parse("3 PH").v(PHASES))
        assertEquals("3", parse("3~").v(PHASES))
        assertEquals("1", parse("1 phase").v(PHASES))
        assertEquals("3", parse("Phase: 3").v(PHASES))
    }

    @Test fun ipEfficiencyInsulation() {
        assertEquals("IP55", parse("IP55").v(IP_RATING))
        assertEquals("IP55", parse("IP 55").v(IP_RATING))
        assertEquals("IP2X", parse("IP2X").v(IP_RATING))
        assertEquals("IE2", parse("IE 2").v(EFFICIENCY_CLASS))
        assertEquals("EFF1", parse("EFF1").v(EFFICIENCY_CLASS))
        assertEquals("91.4", parse("EFF. 91,4 %").v(EFFICIENCY_PERCENT))
        assertEquals("H", parse("Insulation class H").v(INSULATION_CLASS))
        assertEquals("B", parse("CL. B").v(INSULATION_CLASS))
    }

    @Test fun caseAndSpacingInsensitive() {
        val r = parse("400 v   50 hz   7.5 kw   1450 Rpm   ip 54")
        assertEquals("400", r.v(VOLTAGE)); assertEquals("50", r.v(FREQUENCY)); assertEquals("7.5", r.v(POWER_KW))
        assertEquals("1450", r.v(SPEED_RPM)); assertEquals("IP54", r.v(IP_RATING))
    }

    // ---- provenance -----------------------------------------------------------------------------

    @Test fun everyValueKeepsItsProvenance() {
        val r = parser.parse(listOf(ocr("x", "415 V  50 Hz", image = "photo-42", conf = 0.91f)))
        val f = r.field(VOLTAGE)
        assertEquals(FieldSource.OCR, f.source)
        assertEquals("photo-42", f.sourceImageId)
        assertEquals("415 V  50 Hz", f.rawText)
        assertEquals(0.91f, f.confidence)
        assertEquals(BoundingBox(10, 50, 900, 80), f.box)
        assertEquals(listOf("photo-42"), r.sourceImageIds)
        assertEquals(NameplateParser.VERSION, r.parserVersion)
    }

    // ---- missing, ambiguous, noisy --------------------------------------------------------------

    @Test fun missingFieldsAreExplicitAndNeverFilled() {
        val r = parse("400 V")
        assertEquals(NameplateField.entries.size, r.fields.size)
        listOf(MANUFACTURER, SERIAL_NUMBER, MODEL_NUMBER, POWER_KW, FREQUENCY, IP_RATING).forEach {
            assertEquals(it.name, FieldStatus.NOT_FOUND, r.s(it)); assertNull(r.v(it))
        }
    }

    @Test fun emptyOcrOutput() {
        val r = parser.parse(emptyList())
        assertTrue(r.fields.all { it.status == FieldStatus.NOT_FOUND })
        val blank = parser.parse(listOf(ocr()))
        assertTrue(blank.fields.all { it.status == FieldStatus.NOT_FOUND })
        assertTrue(blank.unparsedLines.isEmpty())
    }

    @Test fun ocrNoiseIsCorrectedButFlagged() {
        val r = parse("14O0 rpm  4l5 V")
        assertEquals("1400", r.v(SPEED_RPM)); assertEquals(FieldStatus.UNCERTAIN, r.s(SPEED_RPM))
        assertTrue(r.field(SPEED_RPM).notes.any { it.contains("OCR noise") })
        assertEquals("415", r.v(VOLTAGE)); assertEquals(FieldStatus.UNCERTAIN, r.s(VOLTAGE))
        val hz = parse("50 H2")
        assertEquals("50", hz.v(FREQUENCY)); assertEquals(FieldStatus.UNCERTAIN, hz.s(FREQUENCY))
    }

    @Test fun ambiguousThousandsSeparatorIsUncertain() {
        val r = parse("1,440 RPM")
        assertEquals("1440", r.v(SPEED_RPM))
        assertEquals(FieldStatus.UNCERTAIN, r.s(SPEED_RPM))
    }

    @Test fun lowConfidenceAndLowQualityPhotosAreUncertain() {
        val low = parser.parse(listOf(ocr("415 V", conf = 0.3f)))
        assertEquals(FieldStatus.UNCERTAIN, low.s(VOLTAGE))
        val blurry = parser.parse(listOf(ocr("415 V", image = "blurry")), lowQualityImageIds = setOf("blurry"))
        assertEquals(FieldStatus.UNCERTAIN, blurry.s(VOLTAGE))
        assertTrue(blurry.field(VOLTAGE).notes.any { it.contains("quality") })
        val unknownConfidence = parser.parse(listOf(ocr("415 V", conf = null)))
        assertEquals(FieldStatus.EXTRACTED, unknownConfidence.s(VOLTAGE))
        assertNull(unknownConfidence.field(VOLTAGE).confidence)
    }

    @Test fun implausibleValuesAndWrongUnits() {
        assertEquals(FieldStatus.UNCERTAIN, parse("5000 Hz").s(FREQUENCY))
        assertEquals(FieldStatus.EXTRACTED, parse("400 Hz").s(FREQUENCY)) // 400 Hz equipment exists
        assertEquals(FieldStatus.UNCERTAIN, parse("cos phi 1.8").s(POWER_FACTOR))
        assertEquals(FieldStatus.UNCERTAIN, parse("Year 2091").s(YEAR))
        // A wrong unit is never coerced into another field.
        val w = parse("415 W")
        assertEquals(FieldStatus.NOT_FOUND, w.s(VOLTAGE)); assertEquals(FieldStatus.NOT_FOUND, w.s(POWER_KW))
        assertEquals(listOf("415 W"), w.unparsedLines)
    }

    @Test fun duplicatesCollapseConflictsArePreserved() {
        val dup = parser.parse(listOf(ocr("415 V", image = "a"), ocr("415V", image = "b", conf = 0.99f)))
        assertEquals(FieldStatus.EXTRACTED, dup.s(VOLTAGE))
        assertEquals("415", dup.v(VOLTAGE))
        assertEquals("b", dup.field(VOLTAGE).sourceImageId) // best-confidence copy kept
        assertTrue(dup.field(VOLTAGE).notes.any { it.contains("2 times") })

        val conflict = parser.parse(listOf(ocr("SN 1234-AB", image = "a"), ocr("SN 1284-AB", image = "b")))
        val f = conflict.field(SERIAL_NUMBER)
        assertEquals(FieldStatus.CONFLICT, f.status)
        assertNull("nothing is chosen automatically", f.value)
        assertEquals(setOf("1234-AB", "1284-AB"), f.alternatives.map { it.value }.toSet())
        assertEquals(setOf("a", "b"), f.alternatives.map { it.sourceImageId }.toSet())
    }

    @Test fun manufacturerIsNotInferredAsCertainFromBrand() {
        val r = parse("WEG", "W22 3~ MOTOR")
        assertEquals("WEG", r.v(BRAND)); assertEquals(FieldStatus.EXTRACTED, r.s(BRAND))
        assertEquals("WEG", r.v(MANUFACTURER)); assertEquals(FieldStatus.UNCERTAIN, r.s(MANUFACTURER))
        assertNull(parse("SEWAGE PUMP").v(BRAND)) // whole words only
    }

    @Test fun dutyTypeIsNotMistakenForModel() {
        val r = parse("DUTY TYPE S1")
        assertEquals("S1", r.v(DUTY))
        assertEquals(FieldStatus.NOT_FOUND, r.s(MODEL_NUMBER))
    }

    @Test fun readingSerialisesWithStableWireNames() {
        val json = Gson().toJson(parse("415 V"))
        assertTrue(json.contains("\"field\":\"voltage\""))
        assertTrue(json.contains("\"status\":\"extracted\""))
        assertTrue(json.contains("\"source\":\"ocr\""))
        assertTrue(json.contains("\"status\":\"not_found\""))
        assertEquals(parse("415 V"), Gson().fromJson(json, NameplateReading::class.java))
    }

    // ---- the exact plates drawn by OcrInstrumentedTest (so a device failure is OCR, not parsing) ----

    @Test fun instrumentedFixturesParseFromCleanText() {
        val iec = parse("SIEMENS", "3~ MOT. 1LE1003-1DB23-4AA4", "No. N1234567890", "400 V  50 Hz  7.5 kW",
            "14.6 A  cos phi 0.83", "1460 rpm  IP55  Th.Cl. F", "IE3 91.0%")
        val iecSeen = iec.fields.filter { it.status != FieldStatus.NOT_FOUND }.joinToString { "${it.field.wire}=${it.value}" }
        println("iec: $iecSeen")
        assertEquals("400", iec.v(VOLTAGE)); assertEquals("50", iec.v(FREQUENCY)); assertEquals("7.5", iec.v(POWER_KW))
        assertEquals("1460", iec.v(SPEED_RPM)); assertEquals("IP55", iec.v(IP_RATING)); assertEquals("IE3", iec.v(EFFICIENCY_CLASS))
        assertEquals("siemens", iec.v(BRAND)?.lowercase())
        val nema = parse("MODEL EM3615T  SER 7F21A0093", "HP 5  VOLTS 230/460  AMPS 13.4/6.7", "RPM 1750  HZ 60  PH 3",
            "INSUL CLASS F  NEMA NOM EFF 89.5")
        println("nema: " + nema.fields.filter { it.status != FieldStatus.NOT_FOUND }.joinToString { "${it.field.wire}=${it.value}" })
        assertEquals("5", nema.v(POWER_HP)); assertEquals("230/460", nema.v(VOLTAGE)); assertEquals("13.4/6.7", nema.v(CURRENT)); assertEquals("89.5", nema.v(EFFICIENCY_PERCENT)); assertEquals("1750", nema.v(SPEED_RPM)); assertEquals("60", nema.v(FREQUENCY)); assertEquals("3", nema.v(PHASES))
        assertTrue(nema.v(MODEL_NUMBER) != null)
        val abb = parse("ABB  M3BP 160MLA 4", "400 V 50 Hz 11 kW", "21.5 A  1465 r/min", "IP55  IE3")
        println("abb: " + abb.fields.filter { it.status != FieldStatus.NOT_FOUND }.joinToString { "${it.field.wire}=${it.value}" })
        assertEquals("400", abb.v(VOLTAGE)); assertEquals("11", abb.v(POWER_KW))
    }

    @Test fun thermalClassLabelWithOcrNoiseIsKeptButUncertain() {
        // Seen on the emulator: ML Kit read "Th.Cl. F" as "Th.CI. F".
        val r = parse("1460 rpm  IP55  Th.CI. F")
        val f = r.field(INSULATION_CLASS)
        assertEquals("F", f.value)
        assertEquals(FieldStatus.UNCERTAIN, f.status)
        assertTrue(f.notes.joinToString(), f.notes.any { "OCR noise" in it })
        assertEquals("F", parse("Th.Cl. F").v(INSULATION_CLASS))
        assertEquals(FieldStatus.EXTRACTED, parse("Th.Cl. F").field(INSULATION_CLASS).status)
    }

    @Test fun serialLabelWithZeroForOIsNotTakenAsTheValue() {
        // Seen on the emulator: ML Kit read "SER. NO. TST2026-0001" as "SER. N0. TST2026-0001".
        assertEquals("TST2026-0001", parse("SER. N0. TST2026-0001").v(SERIAL_NUMBER))
        assertEquals("TST2026-0001", parse("SER. NO. TST2026-0001").v(SERIAL_NUMBER))
        assertEquals("EM3615T", parse("MODEL N0 EM3615T").v(MODEL_NUMBER))
        // A bare label never becomes a value.
        assertEquals(FieldStatus.NOT_FOUND, parse("SER. NO.").field(SERIAL_NUMBER).status)
    }
}
