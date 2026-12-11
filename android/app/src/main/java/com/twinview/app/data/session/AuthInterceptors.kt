package com.twinview.app.data.session

import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route

/** Adds the project API key to every request, and the anon key as bearer when none is set. */
class ApiKeyInterceptor(private val anonKey: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        val b = req.newBuilder().header("apikey", anonKey)
        if (req.header("Authorization") == null) b.header("Authorization", "Bearer $anonKey")
        return chain.proceed(b.build())
    }
}

/** Attaches the signed-in user's JWT (refreshing it shortly before expiry). */
class UserTokenInterceptor(private val sessions: SessionManager) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = sessions.validAccessToken() ?: return chain.proceed(chain.request())
        return chain.proceed(chain.request().newBuilder().header("Authorization", "Bearer $token").build())
    }
}

/** On HTTP 401, refreshes once and retries; gives up (and signs out) if refresh is rejected. */
class TokenRefreshAuthenticator(private val sessions: SessionManager) : Authenticator {
    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.priorResponse != null) return null // already retried once
        val sent = response.request.header("Authorization")?.removePrefix("Bearer ")?.trim()
        if (sent == null || sessions.currentAccessToken == null) return null
        val fresh = sessions.refreshBlocking(sent) ?: return null
        if (fresh == sent) return null
        return response.request.newBuilder().header("Authorization", "Bearer $fresh").build()
    }
}
