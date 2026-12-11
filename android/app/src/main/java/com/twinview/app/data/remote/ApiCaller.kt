package com.twinview.app.data.remote

import com.twinview.app.core.config.AppConfig
import com.twinview.app.core.logging.Logger
import com.twinview.app.core.sync.DataChanges
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import kotlinx.coroutines.CancellationException
import retrofit2.Response

/**
 * Executes a Retrofit call and converts every outcome into [AppResult]:
 * HTTP errors via [ErrorMapper], exceptions (offline, timeout, parse) likewise.
 * Coroutine cancellation is always re-thrown.
 *
 * Failures are logged (tag `TV/ApiCaller`) with the HTTP method, path, status, the server's
 * error code and message, and the mapped [AppError]. Query strings, headers and bodies are not
 * logged, so tokens, API keys and user content never reach Logcat.
 */
class ApiCaller(
    private val config: AppConfig,
    private val errors: ErrorMapper,
    private val logger: Logger,
    private val changes: DataChanges? = null,
) {
    suspend fun <T : Any> call(source: ApiSource, block: suspend () -> Response<T>): AppResult<T> =
        execute(source, block) { body -> body?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.Unknown("Empty response")) }

    /** For calls whose response body is irrelevant (DELETE, logout, recover); [B] is inferred from the call. */
    suspend fun <B> callUnit(source: ApiSource, block: suspend () -> Response<B>): AppResult<Unit> =
        execute(source, block) { AppResult.Success(Unit) }

    private suspend fun <B, T> execute(
        source: ApiSource,
        block: suspend () -> Response<B>,
        onSuccess: (B?) -> AppResult<T>,
    ): AppResult<T> {
        if (!config.isConfigured) {
            return AppResult.Failure(AppError.Misconfigured("SUPABASE_URL / SUPABASE_ANON_KEY are not set in local.properties"))
        }
        return try {
            val res = block()
            if (res.isSuccessful) {
                changes?.let { c ->
                    val request = res.raw().request
                    if (DataChanges.isMutation(request.method, request.url.encodedPath)) c.markChanged()
                }
                onSuccess(res.body())
            } else {
                val raw = res.errorBody()?.use { it.string() }
                val error = errors.fromHttp(res.code(), raw, source)
                val request = res.raw().request
                logger.w(
                    TAG,
                    "$source ${request.method} ${request.url.encodedPath} → HTTP ${res.code()} " +
                        "${errors.info(raw).describe()} → ${error::class.simpleName}",
                )
                AppResult.Failure(error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val error = errors.fromException(e)
            // Retrofit parse and transport exception messages can include server/user supplied
            // text. Keep diagnostics useful without logging response bodies, tokens, or content.
            logger.w(TAG, "$source call failed: ${e.javaClass.simpleName} → ${error::class.simpleName}")
            AppResult.Failure(error)
        }
    }

    private companion object { const val TAG = "ApiCaller" }
}

/** PostgREST equality filter value. */
fun eq(value: String) = "eq.$value"
