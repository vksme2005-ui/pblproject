package com.twinview.app.domain.result

import com.twinview.app.domain.validation.FieldErrors

/**
 * Every failure the app can show. The UI layer turns these into localized text
 * (see ui/common/ErrorText.kt); [detail] is diagnostic text and is not shown verbatim.
 */
sealed class AppError(open val detail: String? = null) {
    /** No connectivity or the server could not be reached. */
    data class Network(override val detail: String? = null) : AppError(detail)
    data class Timeout(override val detail: String? = null) : AppError(detail)
    /** Session missing/expired and could not be refreshed: user must sign in again. */
    data object Unauthorized : AppError()
    data object Forbidden : AppError()
    data object NotFound : AppError()
    /** Unique-constraint style conflicts, e.g. a duplicate serial number. */
    data class Conflict(val reason: ConflictReason = ConflictReason.GENERIC, override val detail: String? = null) : AppError(detail)
    data class Validation(val fields: FieldErrors) : AppError()
    /** Server-side business message that is safe to show (e.g. wrong password). */
    data class Rejected(val userMessage: String) : AppError(userMessage)
    data class RateLimited(override val detail: String? = null) : AppError(detail)
    /** Feature unavailable on the server, e.g. no AI provider configured. */
    data class ServiceUnavailable(override val detail: String? = null) : AppError(detail)
    /**
     * The Supabase project is reachable but not set up for this app version: a table, RPC,
     * storage bucket or Edge Function the call needs does not exist (migrations not applied /
     * functions not deployed). [detail] carries the server's code and message for Logcat.
     */
    data class BackendNotReady(override val detail: String? = null) : AppError(detail)
    /** Build is missing configuration (e.g. SUPABASE_URL not set). */
    data class Misconfigured(override val detail: String) : AppError(detail)
    data class Server(val httpCode: Int, override val detail: String? = null) : AppError(detail)
    data class Unknown(override val detail: String? = null) : AppError(detail)
}

enum class ConflictReason { GENERIC, DUPLICATE_SERIAL, EMAIL_IN_USE }
