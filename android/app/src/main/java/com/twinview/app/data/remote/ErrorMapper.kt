package com.twinview.app.data.remote

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.twinview.app.data.remote.dto.AuthErrorDto
import com.twinview.app.data.remote.dto.PostgrestErrorDto
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.ConflictReason
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.Issue
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/** Which Supabase API produced an error body; each has its own error shape. */
enum class ApiSource { AUTH, REST, STORAGE, FUNCTIONS }

/** Machine-readable code + safe upstream metadata pulled out of a Supabase error body. */
data class ServerErrorInfo(
    val code: String?,
    val message: String?,
    val providerStatus: Int? = null,
    val providerCode: String? = null,
    val providerStage: String? = null,
) {
    /** Compact single-line form for Logcat; provider metadata is limited to allowlisted identifiers. */
    fun describe(): String {
        val upstream = listOfNotNull(
            providerStatus?.let { "HTTP $it" },
            providerCode,
            providerStage,
        ).takeIf { it.isNotEmpty() }?.joinToString("/")?.let { "[provider $it]" }
        return listOfNotNull(code?.let { "[$it]" }, message, upstream).joinToString(" ").ifEmpty { "(no error body)" }
    }
}

/** Translates HTTP failures and exceptions into [AppError]. Pure: no Android or Retrofit types. */
class ErrorMapper(private val gson: Gson) {

    fun fromException(t: Throwable): AppError = when (t) {
        is SocketTimeoutException -> AppError.Timeout(t.message)
        is InterruptedIOException -> AppError.Timeout(t.message)
        is IOException -> AppError.Network(t.message)
        is com.google.gson.JsonParseException -> AppError.Unknown("Malformed server response")
        else -> AppError.Unknown(t.message ?: t.javaClass.simpleName)
    }

    fun fromHttp(code: Int, body: String?, source: ApiSource): AppError = when (source) {
        ApiSource.AUTH -> auth(code, body)
        ApiSource.REST -> rest(code, body)
        ApiSource.FUNCTIONS -> functions(code, body)
        ApiSource.STORAGE -> storage(code, body)
    }

    /**
     * Extracts the server's own error code and message from any of the Supabase body shapes:
     * PostgREST `{code,message}`, GoTrue `{error_code,msg}` / `{error,error_description}`,
     * Storage `{statusCode,error,message}`, Edge runtime `{code,message}` and TwinView
     * functions `{error:{code,message}}`. Messages are truncated; bodies never contain tokens.
     */
    fun info(body: String?): ServerErrorInfo {
        val o = body?.takeIf { it.isNotBlank() }?.let { runCatching { gson.fromJson(it, JsonObject::class.java) }.getOrNull() }
            ?: return ServerErrorInfo(null, body?.trim()?.take(MAX_MESSAGE)?.ifEmpty { null })
        val inner = o.get("error")?.takeIf { it.isJsonObject }?.asJsonObject
        fun str(obj: JsonObject?, vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
            obj?.get(k)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
        val code = str(inner, "code") ?: str(o, "error_code", "code") ?: str(o, "error")
        val message = str(inner, "message") ?: str(o, "message", "msg", "error_description") ?: str(o, "error")
        val details = inner?.get("details")?.takeIf { it.isJsonObject }?.asJsonObject
        val providerStatus = details?.get("provider_status")
            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asInt
            ?.takeIf { it in 100..599 }
        val providerCode = safeIdentifier(details?.get("provider_code")?.takeIf { it.isJsonPrimitive }?.asString)
        val providerStage = safeIdentifier(details?.get("stage")?.takeIf { it.isJsonPrimitive }?.asString)
        return ServerErrorInfo(code, message?.take(MAX_MESSAGE), providerStatus, providerCode, providerStage)
    }

    private inline fun <reified T> parse(body: String?): T? =
        body?.takeIf { it.isNotBlank() }?.let { runCatching { gson.fromJson(it, T::class.java) }.getOrNull() }

    private fun auth(code: Int, body: String?): AppError {
        val e = parse<AuthErrorDto>(body)
        val errorCode = e?.errorCode ?: e?.error
        val message = e?.msg ?: e?.message ?: e?.errorDescription
        return when {
            code == 429 || errorCode == "over_request_rate_limit" || errorCode == "over_email_send_rate_limit" ->
                AppError.RateLimited(message)
            errorCode == "user_already_exists" || errorCode == "email_exists" -> AppError.Conflict(ConflictReason.EMAIL_IN_USE, message)
            errorCode == "weak_password" -> AppError.Validation(mapOf(Field.PASSWORD to Issue.PASSWORD_WEAK))
            errorCode == "invalid_credentials" || errorCode == "invalid_grant" ->
                AppError.Rejected(message ?: "Invalid email or password.")
            errorCode == "email_not_confirmed" -> AppError.Rejected(message ?: "Email not confirmed.")
            code == 401 || code == 403 -> AppError.Unauthorized
            code in 400..499 && message != null -> AppError.Rejected(message)
            else -> generic(code, body)
        }
    }

    private fun rest(code: Int, body: String?): AppError {
        val e = parse<PostgrestErrorDto>(body)
        val pgCode = e?.code
        val detail = info(body).describe()
        return when {
            // Schema objects missing: the project's migrations have not been applied.
            pgCode in MISSING_SCHEMA_CODES -> AppError.BackendNotReady(detail)
            pgCode == "23505" || code == 409 -> AppError.Conflict(
                if (e?.message.orEmpty().contains("serial")) ConflictReason.DUPLICATE_SERIAL else ConflictReason.GENERIC,
                e?.message,
            )
            pgCode == "42501" || code == 403 -> AppError.Forbidden
            pgCode == "PGRST301" || pgCode == "PGRST303" || code == 401 -> AppError.Unauthorized
            pgCode == "23514" || pgCode == "22P02" || pgCode == "23503" -> AppError.Server(code, detail)
            else -> generic(code, detail)
        }
    }

    private fun storage(code: Int, body: String?): AppError {
        val i = info(body)
        return when {
            i.code == "Bucket not found" || i.message == "Bucket not found" -> AppError.BackendNotReady(i.describe())
            else -> generic(code, i.describe())
        }
    }

    private fun functions(code: Int, body: String?): AppError {
        val i = info(body)
        return when {
            // Edge runtime's own 404 (function not deployed) vs. a TwinView function's 404 ({error:{...}}).
            code == 404 && i.code == "NOT_FOUND" -> AppError.BackendNotReady(i.describe())
            code == 503 && i.code == "ai_not_configured" -> AppError.BackendNotReady(i.describe())
            code == 429 -> AppError.RateLimited(i.message)
            code == 401 -> AppError.Unauthorized
            code == 404 -> AppError.NotFound
            code == 422 && i.message != null -> AppError.Rejected(i.message)
            code == 502 || code == 503 -> AppError.ServiceUnavailable(i.message)
            else -> generic(code, i.describe())
        }
    }

    private fun generic(code: Int, detail: String?): AppError = when (code) {
        401 -> AppError.Unauthorized
        403 -> AppError.Forbidden
        404 -> AppError.NotFound
        408 -> AppError.Timeout(detail)
        409 -> AppError.Conflict(ConflictReason.GENERIC, detail)
        429 -> AppError.RateLimited(detail)
        else -> AppError.Server(code, detail?.take(MAX_MESSAGE))
    }

    companion object {
        private const val MAX_MESSAGE = 300
        private val SAFE_IDENTIFIER = Regex("[A-Za-z0-9_.-]{1,80}")

        private fun safeIdentifier(value: String?): String? = value?.takeIf { SAFE_IDENTIFIER.matches(it) }

        /**
         * PGRST205 table/view not in schema cache, PGRST202 RPC not found, PGRST200 relationship
         * (embed) not found, 42P01 undefined table, 42883 undefined function, 3F000 invalid schema.
         */
        val MISSING_SCHEMA_CODES = setOf("PGRST205", "PGRST202", "PGRST200", "42P01", "42883", "3F000")
    }
}
