package com.twinview.app.core.sync

import java.util.concurrent.atomic.AtomicLong

/**
 * App-wide "something was written" counter. [com.twinview.app.data.remote.ApiCaller] bumps it after
 * every successful mutating request, so screens can tell whether their data may be out of date
 * without polling the server.
 */
class DataChanges {
    private val counter = AtomicLong(0)

    val version: Long get() = counter.get()

    fun markChanged() {
        counter.incrementAndGet()
    }

    companion object {
        /** True for requests that can change user data. Read-only POSTs (RPC reads, auth, signed URLs) are excluded. */
        fun isMutation(method: String, path: String): Boolean {
            if (method.equals("GET", true) || method.equals("HEAD", true) || method.equals("OPTIONS", true)) return false
            return !path.contains("/rest/v1/rpc/") && !path.contains("/auth/v1/") && !path.contains("/storage/v1/object/sign/")
        }
    }
}

/**
 * Decides when a screen that becomes visible again should reload: only when no load is running and
 * either data was written since the last successful load or that load is older than [maxAgeMs].
 * Not thread-safe; use from the main thread (ViewModel scope).
 */
class RefreshGate(
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var loadedVersion = NEVER
    private var loadedAt = 0L
    private var inFlight = false

    fun shouldRefresh(currentVersion: Long): Boolean =
        !inFlight && (loadedVersion == NEVER || currentVersion != loadedVersion || now() - loadedAt >= maxAgeMs)

    /** Call when a load starts, with the [DataChanges.version] it will reflect. */
    fun started(version: Long) {
        inFlight = true
        loadedVersion = version
    }

    fun finished(success: Boolean) {
        inFlight = false
        if (success) loadedAt = now() else loadedVersion = NEVER
    }

    companion object {
        const val DEFAULT_MAX_AGE_MS = 60_000L
        private const val NEVER = -1L
    }
}
