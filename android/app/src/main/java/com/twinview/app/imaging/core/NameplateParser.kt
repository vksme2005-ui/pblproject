package com.twinview.app.imaging.core

import java.util.Calendar
import java.util.Locale

/**
 * Extracts identification and rating fields from OCR text of industrial nameplates.
 *
 * Principles:
 * - Only text that is actually on the photo produces a value (source = OCR). Nothing is inferred.
 * - Doubt is preserved, never resolved by guessing: noisy characters, implausible values, low engine
 *   confidence or a poor photo give UNCERTAIN; different readings of one field give CONFLICT.
 * - Every value keeps its raw text, confidence, photo id and bounding box.
 */
class NameplateParser(
    private val minConfidence: Float = 0.5f,
    private val currentYear: Int = Calendar.getInstance().get(Calendar.YEAR),
) {
    /**
     * @param results OCR output of the session's nameplate photos.
     * @param lowQualityImageIds photos whose quality verdict was RETAKE: their readings are never better than UNCERTAIN.
     */
    fun parse(results: List<OcrResult>, lowQualityImageIds: Set<String> = emptySet()): NameplateReading {
        val raw = mutableMapOf<NameplateField, MutableList<FieldCandidate>>()
        val unparsed = mutableListOf<String>()

        for (result in results) {
            val lowQuality = result.sourceImageId in lowQualityImageIds
            for (block in result.blocks) {
                val lines = block.lines
                for ((i, line) in lines.withIndex()) {
                    val text = normalise(line.text)
                    if (text.isBlank()) continue
                    val next = lines.getOrNull(i + 1)
                    val found = extractFromLine(text, next?.let { normalise(it.text) })
                    if (found.isEmpty()) {
                        unparsed += line.text.trim()
                        continue
                    }
                    for (m in found) {
                        val notes = m.notes.toMutableList()
                        val conf = line.confidence
                        if (conf != null && conf < minConfidence) notes += "low OCR confidence (${"%.2f".format(Locale.US, conf)})"
                        if (lowQuality) notes += "photo quality too low for a reliable reading"
                        raw.getOrPut(m.field) { mutableListOf() } += FieldCandidate(
                            value = m.value, unit = m.unit, rawText = line.text.trim(), confidence = conf,
                            sourceImageId = result.sourceImageId, box = line.box, notes = notes,
                        )
                    }
                }
            }
        }

        addManufacturerFromBrand(raw)

        val fields = NameplateField.entries.map { f -> resolve(f, raw[f].orEmpty()) }
        return NameplateReading(
            parserVersion = VERSION,
            sourceImageIds = results.map { it.sourceImageId }.distinct(),
            fields = fields,
            unparsedLines = unparsed,
        )
    }

    // ---- resolution ------------------------------------------------------------------------------

    private fun resolve(field: NameplateField, candidates: List<FieldCandidate>): ExtractedField {
        if (candidates.isEmpty()) return ExtractedField(field, FieldStatus.NOT_FOUND)
        // Duplicates (same normalised value) collapse into one reading; keep the best-confidence copy.
        val distinct = candidates.groupBy { it.value.uppercase(Locale.ROOT) + "|" + (it.unit ?: "") }.values.map { same ->
            val best = same.maxBy { it.confidence ?: -1f }
            val allNotes = same.flatMap { it.notes }.distinct()
            best.copy(occurrences = same.size, notes = allNotes)
        }
        if (distinct.size > 1) {
            return ExtractedField(
                field, FieldStatus.CONFLICT,
                notes = listOf("${distinct.size} different readings; choose the correct one"),
                alternatives = distinct,
            )
        }
        val c = distinct.single()
        val notes = c.notes + if (c.occurrences > 1) listOf("read ${c.occurrences} times") else emptyList()
        return ExtractedField(
            field = field,
            status = if (c.notes.isEmpty()) FieldStatus.EXTRACTED else FieldStatus.UNCERTAIN,
            value = c.value, unit = c.unit, confidence = c.confidence, rawText = c.rawText,
            sourceImageId = c.sourceImageId, box = c.box, notes = notes, alternatives = distinct,
        )
    }

    /**
     * A known brand printed on the plate is OCR text, so BRAND can be EXTRACTED. MANUFACTURER is only
     * extracted from an explicit label; without one, the brand is offered as an UNCERTAIN manufacturer.
     */
    private fun addManufacturerFromBrand(raw: MutableMap<NameplateField, MutableList<FieldCandidate>>) {
        if (!raw[NameplateField.MANUFACTURER].isNullOrEmpty()) return
        val brands = raw[NameplateField.BRAND].orEmpty()
        if (brands.isEmpty()) return
        raw[NameplateField.MANUFACTURER] = brands.map {
            it.copy(notes = it.notes + "taken from the brand name; the plate has no manufacturer label")
        }.toMutableList()
    }

    // ---- line extraction -------------------------------------------------------------------------

    private data class Match(val field: NameplateField, val value: String, val unit: String? = null, val notes: List<String> = emptyList())

    private fun extractFromLine(text: String, nextLine: String?): List<Match> {
        val out = mutableListOf<Match>()

        // Two layouts exist: IEC "400 V  50 Hz  7.5 kW" (value, then unit) and NEMA "HP 5  VOLTS 460  HZ 60"
        // (label, then value). Reading a label-first line as value-then-unit would pair "5" with
        // "VOLTS", so each line is read in exactly one layout.
        val labelFirst = LABEL_FIRST_LINE.containsMatchIn(text)
        val kw = if (labelFirst) KW_LABEL else KW
        val hp = if (labelFirst) HP_LABEL else HP
        val volt = if (labelFirst) VOLT_LABEL else VOLT
        val amp = if (labelFirst) AMP_LABEL else AMP
        val hz = if (labelFirst) HZ_LABEL else HZ
        numberWithUnit(text, kw, NameplateField.POWER_KW, "kW", 0.01..100_000.0)?.let(out::addAll)
        numberWithUnit(text, hp, NameplateField.POWER_HP, "HP", 0.01..130_000.0)?.let(out::addAll)
        numberWithUnit(text, volt, NameplateField.VOLTAGE, "V", 1.0..35_000.0, allowList = true)?.let(out::addAll)
        numberWithUnit(text, amp, NameplateField.CURRENT, "A", 0.01..20_000.0, allowList = true)?.let(out::addAll)
        numberWithUnit(text, hz, NameplateField.FREQUENCY, "Hz", 10.0..1_000.0, allowList = true, typical = 16.0..400.0)?.let(out::addAll)
        rpm(text, labelFirst)?.let(out::add)
        phases(text, labelFirst)?.let(out::add)
        powerFactor(text)?.let(out::add)
        IP.find(text)?.let { m ->
            val v = "IP" + m.groupValues[1].uppercase() + m.groupValues[2].uppercase()
            out += Match(NameplateField.IP_RATING, v)
        }
        INSULATION.find(text)?.let { out += Match(NameplateField.INSULATION_CLASS, it.groupValues[1].uppercase()) }
            ?: INSULATION_NOISY.find(text)?.let { m ->
                // "Th.Cl." (thermal class) where OCR read the l as I or 1: kept, but flagged.
                out += Match(NameplateField.INSULATION_CLASS, m.groupValues[2].uppercase(), null,
                    listOf("label read as '${m.groupValues[1].trim()}' (OCR noise)"))
            }
        EFF_CLASS.find(text)?.let { m ->
            val v = m.groupValues[1].ifEmpty { null }?.let { "IE$it" } ?: "EFF${m.groupValues[2]}"
            out += Match(NameplateField.EFFICIENCY_CLASS, v)
        }
        (EFF_PCT.find(text) ?: if (labelFirst || NOM_EFF.containsMatchIn(text)) NOM_EFF.find(text) else null)?.let { m -> number(m.groupValues[1])?.let { n ->
            out += Match(NameplateField.EFFICIENCY_PERCENT, n.value, "%", n.notes + range(n, 30.0..100.0))
        } }
        DUTY.find(text)?.let { m -> out += Match(NameplateField.DUTY, m.groupValues[1].replace(" ", "").uppercase()) }
        FRAME.find(text)?.let { m -> out += Match(NameplateField.FRAME, m.groupValues[1].replace(" ", "").uppercase()) }
        AMBIENT.find(text)?.let { m -> number(m.groupValues[1])?.let { n ->
            out += Match(NameplateField.AMBIENT_TEMP, n.value, "°C", n.notes + range(n, -50.0..80.0))
        } }
        WEIGHT.find(text)?.let { m -> number(m.groupValues[1])?.let { n ->
            out += Match(NameplateField.WEIGHT, n.value, "kg", n.notes + range(n, 0.1..500_000.0))
        } }
        YEAR.find(text)?.let { m ->
            val y = m.groupValues[1].toInt()
            out += Match(NameplateField.YEAR, m.groupValues[1], null, if (y > currentYear + 1) listOf("year is in the future") else emptyList())
        }

        // Identification (labelled values; the value may be on the next line).
        labelled(text, nextLine, SERIAL)?.let { out += Match(NameplateField.SERIAL_NUMBER, it.first, null, it.second) }
        labelled(text, nextLine, MODEL)?.let { out += Match(NameplateField.MODEL_NUMBER, it.first, null, it.second) }
        MANUFACTURER_LABEL.find(text)?.let { m ->
            val v = m.groupValues[1].trim().trimEnd('.', ',')
            if (v.length >= 2) out += Match(NameplateField.MANUFACTURER, v)
        }
        brand(text)?.let { out += Match(NameplateField.BRAND, it) }
        DESIGNATION.find(text)?.let { m -> out += Match(NameplateField.DESIGNATION, m.value.trim().replace(Regex("\\s+"), " ").uppercase()) }

        return out
    }

    private data class Num(val value: String, val numeric: Double, val notes: List<String>)

    /** Parses one number, fixing common OCR confusions (O->0, I/l->1) but flagging that it did. */
    private fun number(raw: String): Num? {
        var s = raw.trim()
        val notes = mutableListOf<String>()
        if (s.any { it in "OoIl" }) {
            val fixed = s.replace('O', '0').replace('o', '0').replace('I', '1').replace('l', '1')
            notes += "OCR noise corrected: '$s' read as '$fixed'"
            s = fixed
        }
        if (!s.any { it.isDigit() }) return null
        // A comma followed by exactly three digits in an integer-like value is a thousands separator.
        s = when {
            Regex("^\\d{1,3}[.,]\\d{3}$").matches(s) && raw.contains(',') -> {
                notes += "'$raw' read as a thousands separator"; s.replace(",", "")
            }
            else -> s.replace(',', '.')
        }
        val d = s.toDoubleOrNull() ?: return null
        val clean = if (d == Math.floor(d) && !s.contains('.')) d.toLong().toString() else stripZeros(s)
        return Num(clean, d, notes)
    }

    private fun stripZeros(s: String) = if (s.contains('.')) s.trimEnd('0').trimEnd('.').ifEmpty { "0" } else s

    private fun range(n: Num, ok: ClosedFloatingPointRange<Double>): List<String> =
        if (n.numeric in ok) emptyList() else listOf("value ${n.value} is outside the plausible range")

    private fun numberWithUnit(
        text: String, rx: Regex, field: NameplateField, unit: String,
        plausible: ClosedFloatingPointRange<Double>, allowList: Boolean = false,
        typical: ClosedFloatingPointRange<Double>? = null,
    ): List<Match>? {
        val res = rx.findAll(text).mapNotNull { m ->
            val notes = mutableListOf<String>()
            if (NOISY_HZ.containsMatchIn(m.value)) notes += "unit read as '${m.value.trim()}' (OCR noise)"
            val parts = m.groupValues[1].split(Regex("\\s*[/\\-]\\s*")).filter { it.isNotBlank() }
            if (parts.size > 1 && !allowList) return@mapNotNull null
            val nums = parts.map { number(it) ?: return@mapNotNull null }
            nums.forEach { n ->
                notes += n.notes
                notes += range(n, plausible)
                if (typical != null && n.numeric in plausible && n.numeric !in typical) notes += "unusual value ${n.value} $unit"
            }
            Match(field, nums.joinToString("/") { it.value }, unit, notes.distinct())
        }.toList()
        return res.ifEmpty { null }
    }

    private fun rpm(text: String, labelFirst: Boolean): Match? {
        val m = (if (labelFirst) RPM_LABEL.find(text) else null) ?: RPM_UNIT.find(text) ?: RPM_LABEL.find(text) ?: return null
        val n = number(m.groupValues[1]) ?: return null
        return Match(NameplateField.SPEED_RPM, n.value, "rpm", n.notes + range(n, 10.0..60_000.0))
    }

    private fun phases(text: String, labelFirst: Boolean): Match? {
        val m = (if (labelFirst) PHASE_LABEL.find(text) else null) ?: PHASE_SYMBOL.find(text) ?: PHASE_LABEL.find(text) ?: return null
        return Match(NameplateField.PHASES, m.groupValues[1])
    }

    private fun powerFactor(text: String): Match? {
        val m = PF.find(text) ?: return null
        val n = number(m.groupValues[1]) ?: return null
        return Match(NameplateField.POWER_FACTOR, n.value, null, n.notes + range(n, 0.1..1.0))
    }

    /** Value after a label on the same line, or on the next line when the label stands alone. */
    private fun labelled(text: String, nextLine: String?, rx: Regex): Pair<String, List<String>>? {
        val m = rx.find(text) ?: return null
        val sameLine = m.groups["v"]?.value?.trim()
        val value = sameLine?.takeIf { it.isNotEmpty() }
            ?: nextLine?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.takeIf { VALUE_TOKEN.matches(it) }
            ?: return null
        val cleaned = value.trimEnd('.', ',', ':', ';')
        if (cleaned.length < 2 || !cleaned.any { it.isLetterOrDigit() }) return null
        // A label fragment ("NO", "N0", "NR", "TYPE") is never a value; better missing than wrong.
        if (LABEL_WORD.matches(cleaned)) return null
        val notes = if (sameLine.isNullOrEmpty()) listOf("value taken from the line below its label") else emptyList()
        return cleaned to notes
    }

    private fun brand(text: String): String? {
        val upper = " " + text.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9 ]"), " ") + " "
        return KNOWN_BRANDS.firstOrNull { upper.contains(" ${it.uppercase(Locale.ROOT)} ") }
    }

    private fun normalise(s: String): String = s
        .replace(' ', ' ').replace('，', ',').replace('：', ':').replace('－', '-').replace('—', '-')
        .replace(Regex("\\s+"), " ").trim()

    companion object {
        const val VERSION = "tv-ocr-parser-1.0.1"

        private const val NUM = "[0-9OoIl]*[0-9][0-9OoIl]*(?:[.,][0-9OoIl]+)?"
        private const val LIST = "$NUM(?:\\s*[/\\-]\\s*$NUM)*"
        private const val NOT_WORD_BEFORE = "(?<![A-Za-z0-9.])"
        private const val NOT_WORD_AFTER = "(?![A-Za-z])"
        private val I = RegexOption.IGNORE_CASE

        private val KW = Regex("$NOT_WORD_BEFORE($NUM)\\s*k\\s*W$NOT_WORD_AFTER", I)
        private val HP = Regex("$NOT_WORD_BEFORE($NUM)\\s*(?:HP|H\\.P\\.)$NOT_WORD_AFTER", I)
        private val VOLT = Regex("$NOT_WORD_BEFORE($LIST)\\s*(?:V|VOLTS?)(?:~)?$NOT_WORD_AFTER", I)
        private val AMP = Regex("$NOT_WORD_BEFORE($LIST)\\s*(?:A|AMPS?|AMPERES?)$NOT_WORD_AFTER", I)
        private val HZ = Regex("$NOT_WORD_BEFORE($LIST)\\s*H\\s*[z2]$NOT_WORD_AFTER", I)
        // Label-first (NEMA-style) forms. Single-letter labels (V, A) are not used: too ambiguous.
        private const val LBL_END = "\\.?\\s*[:=]?\\s*"
        private val LABEL_FIRST_LINE = Regex(
            "^\\s*(?:HP|H\\.P\\.|KW|VOLTS?|VOLTAGE|AMPS?|AMPERES?|HZ|HERTZ|FREQ(?:UENCY)?|CYCLES|RPM|PH|PHASES?)$LBL_END[0-9]", I,
        )
        private val KW_LABEL = Regex("\\bKW$LBL_END($NUM)(?![0-9])", I)
        private val HP_LABEL = Regex("(?:\\bHP|\\bH\\.P\\.)$LBL_END($NUM)(?![0-9])", I)
        private val VOLT_LABEL = Regex("\\b(?:VOLTS?|VOLTAGE)$LBL_END($LIST)(?![0-9])", I)
        private val AMP_LABEL = Regex("\\b(?:AMPS?|AMPERES?)$LBL_END($LIST)(?![0-9])", I)
        private val HZ_LABEL = Regex("\\b(?:HZ|HERTZ|FREQ(?:UENCY)?|CYCLES)$LBL_END($LIST)(?![0-9])", I)
        private val NOM_EFF = Regex("\\bNOM(?:INAL)?\\.?\\s*EFF(?:ICIENCY)?\\.?\\s*[:=]?\\s*($NUM)\\s*%?", I)
        private val NOISY_HZ = Regex("H\\s*2$", I)
        private val RPM_UNIT = Regex("$NOT_WORD_BEFORE($NUM)\\s*(?:rpm|r\\.p\\.m\\.?|r/min|1/min|min-1|min⁻¹)", I)
        private val RPM_LABEL = Regex("\\b(?:rpm|speed)\\s*[:=]?\\s*($NUM)\\b", I)
        private val PHASE_SYMBOL = Regex("(?<![0-9])([13])\\s*(?:~|ph\\b|ph\\.|-?\\s*phase\\b|Φ|φ)", I)
        private val PHASE_LABEL = Regex("\\b(?:phases?|ph)\\s*[:=]?\\s*([13])\\b", I)
        private val PF = Regex("(?:cos\\s*(?:φ|ϕ|Φ|phi|ø)|\\bp\\.?\\s*f\\.?(?=\\s*[:=0-9])|power\\s*factor)\\s*[:=]?\\s*($NUM)", I)
        private val IP = Regex("\\bI\\s*P\\s*([0-6X])\\s*([0-9X])(?![0-9])", I)
        private val INSULATION = Regex("\\b(?:INS(?:UL(?:ATION)?)?\\.?\\s*CL(?:ASS)?|INS\\.?|CL(?:ASS)?)\\.?\\s*[:.]?\\s*([ABEFH])\\b", I)
        private val INSULATION_NOISY = Regex("\\b(TH\\.?\\s*C[I1]\\.?)\\s*[:.]?\\s*([ABEFH])\\b", I)
        private val EFF_CLASS = Regex("\\bIE\\s*([1-5])\\b|\\bEFF\\s*([123])\\b", I)
        private val EFF_PCT = Regex("(?:\\beff(?:iciency)?\\.?|η)\\s*[:=]?\\s*($NUM)\\s*%", I)
        private val DUTY = Regex("\\bduty\\s*(?:type|cycle)?\\s*[:.]?\\s*(S\\s*(?:10|[1-9]))\\b", I)
        private val FRAME = Regex("\\b(?:frame(?:\\s*size)?|fr\\.)\\s*[:.]?\\s*([0-9]{2,3}\\s*[A-Z]{0,2})\\b", I)
        private val AMBIENT = Regex("\\bamb(?:ient)?\\.?\\s*(?:temp\\.?)?\\s*[:=]?\\s*(-?$NUM)\\s*°?\\s*C\\b", I)
        private val WEIGHT = Regex("$NOT_WORD_BEFORE($NUM)\\s*kg\\b", I)
        private val YEAR = Regex("\\b(?:year|yr|mfg\\.?(?:\\s*(?:year|date))?|date)\\s*[:.]?\\s*((?:19|20)[0-9]{2})\\b", I)

        private const val VALUE = "(?<v>[A-Z0-9][A-Z0-9\\-/.]{1,39})?"
        private val LABEL_WORD = Regex("N[O0R]|NUMBER|TYPE|TYP|MODEL|SERIAL|SER|SN|NO\\.?", I)
        private val VALUE_TOKEN = Regex("[A-Z0-9][A-Z0-9\\-/.]{1,39}", I)
        private val SERIAL = Regex(
            "\\b(?:S\\s*/\\s*N|SN|SER(?:IAL)?\\.?\\s*(?:N[O0]|NR|NUMBER|#)?|SL\\.?\\s*N[O0]|FAB(?:R)?\\.?\\s*-?\\s*N[O0R])\\.?\\s*[:#.\\-]?\\s*$VALUE", I,
        )
        private val MODEL = Regex(
            "(?<!DUTY\\s)(?<!DUTY)\\b(?:MODEL(?:\\s*N[O0])?|MOD\\.|TYPE|TYP|CAT(?:ALOG)?\\.?\\s*N[O0]|PART\\s*N[O0])\\.?\\s*[:#.]?\\s*$VALUE", I,
        )
        private val MANUFACTURER_LABEL = Regex("\\b(?:MANUFACTURER|MFR|MFD\\.?\\s*BY|MADE\\s*BY|MAKE)\\s*[:.]?\\s*(.{2,60})$", I)
        private val DESIGNATION = Regex(
            "(?:\\b[A-Z0-9~\\-]+\\s+){0,2}\\b(?:INDUCTION\\s+)?(?:MOTOR|PUMP|GENERATOR|ALTERNATOR|COMPRESSOR|GEARBOX|GEARED\\s+MOTOR|TRANSFORMER|BLOWER|FAN)\\b",
            I,
        )

        /** Brand names matched as whole words. A match is a reading of printed text, not an inference. */
        val KNOWN_BRANDS = listOf(
            "ABB", "Siemens", "WEG", "Kirloskar", "Crompton Greaves", "Crompton", "Bharat Bijlee", "Havells",
            "CG Power", "Grundfos", "KSB", "Schneider Electric", "Toshiba", "Hitachi", "Mitsubishi", "Baldor",
            "Leeson", "Marathon", "Nidec", "Lafert", "Brook Crompton", "SEW-Eurodrive", "SEW", "Bonfiglioli",
            "Danfoss", "Atlas Copco", "Ingersoll Rand", "Kaeser", "Cummins", "Caterpillar", "Emerson", "Teco",
            "Hyundai", "Lenze", "Nord", "Wilo", "Ebara", "Lubi", "Texmo", "Remi", "Rotomotive", "Godrej",
            "Regal", "Franklin Electric", "Xylem", "Flowserve", "Sulzer", "Elgi", "Mahindra",
        ).sortedByDescending { it.length } // longest first: "Crompton Greaves" before "Crompton"
    }
}
