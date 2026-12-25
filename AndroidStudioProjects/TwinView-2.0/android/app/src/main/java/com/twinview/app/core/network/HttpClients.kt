package com.twinview.app.core.network

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.twinview.app.core.config.AppConfig
import com.twinview.app.core.logging.Logger
import com.twinview.app.data.session.ApiKeyInterceptor
import com.twinview.app.data.session.SessionManager
import com.twinview.app.data.session.TokenRefreshAuthenticator
import com.twinview.app.data.session.UserTokenInterceptor
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object HttpClients {
    /** serializeNulls lets PATCH requests clear optional columns. Write DTOs never contain owner_id. */
    val gson: Gson = GsonBuilder().serializeNulls().create()

    /** Anon-key client: auth endpoints and token refresh. */
    fun base(config: AppConfig, logger: Logger): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(config.connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(config.readTimeoutSeconds, TimeUnit.SECONDS)
            .writeTimeout(config.readTimeoutSeconds, TimeUnit.SECONDS)
            .addInterceptor(ApiKeyInterceptor(config.supabaseAnonKey))
            .apply {
                if (config.httpLogging) {
                    addInterceptor(
                        HttpLoggingInterceptor { logger.d("HTTP", it) }.apply {
                            level = HttpLoggingInterceptor.Level.BASIC
                            redactHeader("Authorization")
                            redactHeader("apikey")
                        },
                    )
                }
            }
            .build()

    /** User client: attaches/refreshes the user's JWT. */
    fun authenticated(base: OkHttpClient, sessions: SessionManager): OkHttpClient =
        base.newBuilder()
            .addInterceptor(UserTokenInterceptor(sessions))
            .authenticator(TokenRefreshAuthenticator(sessions))
            .build()

    fun withReadTimeout(client: OkHttpClient, seconds: Long): OkHttpClient =
        client.newBuilder().readTimeout(seconds, TimeUnit.SECONDS).callTimeout(seconds + 10, TimeUnit.SECONDS).build()

    fun retrofit(baseUrl: String, client: OkHttpClient): Retrofit =
        Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
}
