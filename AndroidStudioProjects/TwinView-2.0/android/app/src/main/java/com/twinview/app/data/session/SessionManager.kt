package com.twinview.app.data.session

import com.twinview.app.core.logging.Logger
import com.twinview.app.core.security.SecureSessionStore
import com.twinview.app.core.security.StoredSession
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.api.AuthApi
import com.twinview.app.data.remote.dto.RefreshBody
import com.twinview.app.data.remote.dto.SessionDto
import com.twinview.app.domain.model.User
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns the Supabase session (access + refresh token). Tokens are kept in memory and persisted
 * encrypted with an Android Keystore key. Refreshing is serialized so concurrent requests that
 * all see an expired token trigger exactly one refresh.
 */
class SessionManager(
    private val authApi: AuthApi,
    private val store: SecureSessionStore,
    private val logger: Logger,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    @Volatile private var session: StoredSession? = store.load()
    private val _user = MutableStateFlow(session?.let { User(it.userId, it.email) })
    val user: StateFlow<User?> = _user.asStateFlow()

    val currentUserId: String? get() = session?.userId
    val currentAccessToken: String? get() = session?.accessToken

    fun saveFrom(dto: SessionDto): User? {
        val s = toStored(dto) ?: return null
        session = s
        store.save(s)
        _user.value = User(s.userId, s.email)
        return _user.value
    }

    fun clear() {
        session = null
        store.clear()
        _user.value = null
    }

    /** Returns an access token valid for at least [MIN_VALIDITY_SECONDS], refreshing if needed. */
    fun validAccessToken(): String? {
        val s = session ?: return null
        if (s.expiresAt - clock() > MIN_VALIDITY_SECONDS) return s.accessToken
        return refreshBlocking(s.accessToken)
    }

    /**
     * Refreshes the session unless another thread already did. [staleToken] is the token the
     * caller saw; if the current token differs, the caller simply retries with the new one.
     * Returns the new access token, or null when the session is no longer valid (signed out).
     */
    @Synchronized
    fun refreshBlocking(staleToken: String?): String? {
        val current = session ?: return null
        if (staleToken != null && current.accessToken != staleToken) return current.accessToken
        return try {
            val res = authApi.refresh("refresh_token", RefreshBody(current.refreshToken)).execute()
            val body = res.body()
            when {
                res.isSuccessful && body != null && saveFrom(body) != null -> session?.accessToken
                res.code() in 400..499 -> {
                    logger.w(TAG, "Refresh rejected (HTTP ${res.code()}); signing out")
                    clear()
                    null
                }
                else -> null // transient server error: keep the session, let the request fail
            }
        } catch (e: java.io.IOException) {
            logger.w(TAG, "Refresh failed: offline", e)
            null
        }
    }

    private fun toStored(dto: SessionDto): StoredSession? {
        val access = dto.accessToken ?: return null
        val refresh = dto.refreshToken ?: return null
        val user = Mappers.user(dto.user) ?: return null
        val expiresAt = dto.expiresAt ?: (clock() + (dto.expiresIn ?: 3600))
        return StoredSession(access, refresh, expiresAt, user.id, user.email)
    }

    private companion object {
        const val TAG = "SessionManager"
        const val MIN_VALIDITY_SECONDS = 60L
    }
}
