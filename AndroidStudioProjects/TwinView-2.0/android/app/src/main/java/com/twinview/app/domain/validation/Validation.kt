package com.twinview.app.domain.validation

import java.math.BigDecimal
import java.time.LocalDate

/** Form fields that can carry a validation message. */
enum class Field {
    EMAIL, PASSWORD, CONFIRM_PASSWORD, FULL_NAME,
    ASSET_NAME, SERIAL_NUMBER, MANUFACTURER, MODEL_NUMBER, LOCATION, INSTALLATION_DATE, SPECIFICATIONS, NOTES,
    TITLE, DESCRIPTION, TECHNICIAN, PERFORMED_ON, NEXT_DUE_ON, COST, DOWNTIME,
    ASSET, CONDITION, INSPECTOR, MESSAGE,
}

enum class Issue { REQUIRED, TOO_LONG, INVALID_EMAIL, PASSWORD_TOO_SHORT, PASSWORD_WEAK, PASSWORDS_DIFFER,
    DATE_IN_FUTURE, DATE_ORDER, INVALID_NUMBER, NEGATIVE, INVALID_FORMAT }

typealias FieldErrors = Map<Field, Issue>

/** Small accumulator so validators read top-to-bottom. */
class Validator {
    private val errors = LinkedHashMap<Field, Issue>()
    val result: FieldErrors get() = errors

    fun check(field: Field, condition: Boolean, issue: Issue) {
        if (!condition && field !in errors) errors[field] = issue
    }

    fun required(field: Field, value: String?) = check(field, !value.isNullOrBlank(), Issue.REQUIRED)

    fun maxLength(field: Field, value: String?, max: Int) =
        check(field, (value?.trim()?.length ?: 0) <= max, Issue.TOO_LONG)
}

object Rules {
    const val PASSWORD_MIN = 8
    private val EMAIL = Regex("^[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun isEmail(value: String): Boolean = EMAIL.matches(value.trim())

    /** Mirrors the Supabase Auth setting `password_requirements = "letters_digits"`. */
    fun passwordIssue(password: String): Issue? = when {
        password.length < PASSWORD_MIN -> Issue.PASSWORD_TOO_SHORT
        password.none { it.isLetter() } || password.none { it.isDigit() } -> Issue.PASSWORD_WEAK
        else -> null
    }

    fun parseDate(value: String?): LocalDate? =
        value?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun parseMoney(value: String?): BigDecimal? =
        value?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { BigDecimal(it) }.getOrNull() }

    fun parseInt(value: String?): Int? = value?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
}

/**
 * Specifications are edited as "Key: value" lines (one per line) and stored as a JSON object.
 * Blank lines are ignored; a line without ':' is an error; keys are trimmed and de-duplicated
 * (last one wins) while preserving order.
 */
object Specifications {
    fun parse(text: String): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val idx = line.indexOf(':')
            if (idx <= 0) return null
            val key = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            if (key.isEmpty() || key.length > 80 || value.length > 200) return null
            out.remove(key)
            out[key] = value
        }
        return out
    }

    fun format(specs: Map<String, String>): String = specs.entries.joinToString("\n") { "${it.key}: ${it.value}" }
}
