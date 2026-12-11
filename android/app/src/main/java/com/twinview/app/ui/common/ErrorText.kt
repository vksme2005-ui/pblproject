package com.twinview.app.ui.common

import android.content.Context
import com.google.android.material.textfield.TextInputLayout
import com.twinview.app.R
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.ConflictReason
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.FieldErrors
import com.twinview.app.domain.validation.Issue
import com.twinview.app.domain.validation.Rules

/** User-facing text for every [AppError]. Diagnostic details are never shown raw. */
fun AppError.toMessage(context: Context): String = when (this) {
    is AppError.Network -> context.getString(R.string.error_network)
    is AppError.Timeout -> context.getString(R.string.error_timeout)
    AppError.Unauthorized -> context.getString(R.string.error_session_expired)
    AppError.Forbidden -> context.getString(R.string.error_forbidden)
    AppError.NotFound -> context.getString(R.string.error_not_found)
    is AppError.Conflict -> when (reason) {
        ConflictReason.DUPLICATE_SERIAL -> context.getString(R.string.error_duplicate_serial)
        ConflictReason.EMAIL_IN_USE -> context.getString(R.string.error_email_in_use)
        ConflictReason.GENERIC -> context.getString(R.string.error_conflict)
    }
    is AppError.Validation -> context.getString(R.string.error_fix_fields)
    is AppError.Rejected -> userMessage
    is AppError.RateLimited -> detail ?: context.getString(R.string.error_rate_limited)
    is AppError.ServiceUnavailable -> detail ?: context.getString(R.string.error_service_unavailable)
    is AppError.BackendNotReady -> context.getString(backendReadinessMessageRes(detail))
    is AppError.Misconfigured -> context.getString(R.string.error_misconfigured)
    is AppError.Server -> context.getString(R.string.error_server, httpCode)
    is AppError.Unknown -> context.getString(R.string.error_unknown)
}

internal fun backendReadinessMessageRes(detail: String?): Int {
    val diagnostic = detail.orEmpty()
    return when {
        diagnostic.contains("PGRST205", ignoreCase = true) ||
            diagnostic.contains("PGRST202", ignoreCase = true) ||
            diagnostic.contains("PGRST200", ignoreCase = true) ||
            diagnostic.contains("42P01", ignoreCase = true) ||
            diagnostic.contains("42883", ignoreCase = true) ||
            diagnostic.contains("3F000", ignoreCase = true) -> R.string.error_backend_schema_not_ready
        diagnostic.contains("Bucket not found", ignoreCase = true) -> R.string.error_backend_storage_not_ready
        diagnostic.contains("ai_not_configured", ignoreCase = true) -> R.string.error_backend_ai_not_ready
        diagnostic.contains("NOT_FOUND", ignoreCase = true) && diagnostic.contains("function", ignoreCase = true) ->
            R.string.error_backend_function_not_ready
        else -> R.string.error_backend_not_ready
    }
}

fun Issue.toMessage(context: Context): String = when (this) {
    Issue.REQUIRED -> context.getString(R.string.v_required)
    Issue.TOO_LONG -> context.getString(R.string.v_too_long)
    Issue.INVALID_EMAIL -> context.getString(R.string.v_invalid_email)
    Issue.PASSWORD_TOO_SHORT -> context.getString(R.string.v_password_short, Rules.PASSWORD_MIN)
    Issue.PASSWORD_WEAK -> context.getString(R.string.v_password_weak)
    Issue.PASSWORDS_DIFFER -> context.getString(R.string.v_passwords_differ)
    Issue.DATE_IN_FUTURE -> context.getString(R.string.v_date_future)
    Issue.DATE_ORDER -> context.getString(R.string.v_date_order)
    Issue.INVALID_NUMBER -> context.getString(R.string.v_invalid_number)
    Issue.NEGATIVE -> context.getString(R.string.v_negative)
    Issue.INVALID_FORMAT -> context.getString(R.string.v_invalid_format)
}

/** Shows each field's error on its TextInputLayout and clears the rest. */
fun bindFieldErrors(context: Context, errors: FieldErrors, fields: Map<Field, TextInputLayout>) {
    fields.forEach { (field, layout) -> layout.error = errors[field]?.toMessage(context) }
    fields.entries.firstOrNull { it.key in errors }?.value?.requestFocus()
}
