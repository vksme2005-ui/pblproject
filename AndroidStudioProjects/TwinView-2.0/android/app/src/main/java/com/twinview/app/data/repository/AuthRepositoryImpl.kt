package com.twinview.app.data.repository

import com.google.gson.Gson
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.AuthApi
import com.twinview.app.data.remote.dto.EmailBody
import com.twinview.app.data.remote.dto.PasswordGrantBody
import com.twinview.app.data.remote.dto.SessionDto
import com.twinview.app.data.remote.dto.SignUpBody
import com.twinview.app.data.remote.dto.UserDto
import com.twinview.app.data.session.SessionManager
import com.twinview.app.domain.model.User
import com.twinview.app.domain.repository.AuthRepository
import com.twinview.app.domain.repository.SignUpOutcome
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap
import kotlinx.coroutines.flow.StateFlow

class AuthRepositoryImpl(
    private val api: AuthApi,
    private val sessions: SessionManager,
    private val caller: ApiCaller,
    private val gson: Gson,
) : AuthRepository {

    override val currentUser: StateFlow<User?> = sessions.user

    override suspend fun signIn(email: String, password: String): AppResult<User> =
        caller.call(ApiSource.AUTH) { api.signIn("password", PasswordGrantBody(email, password)) }.flatMap { dto ->
            sessions.saveFrom(dto)?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.Unknown("Incomplete session"))
        }

    override suspend fun signUp(email: String, password: String, fullName: String): AppResult<SignUpOutcome> =
        caller.call(ApiSource.AUTH) { api.signUp(SignUpBody(email, password, mapOf("full_name" to fullName))) }.flatMap { json ->
            // With email confirmation off, GoTrue returns a session; with it on, only the user.
            if (json.has("access_token")) {
                val session = gson.fromJson(json, SessionDto::class.java)
                sessions.saveFrom(session)?.let { AppResult.Success(SignUpOutcome.SignedIn(it)) }
                    ?: AppResult.Failure(AppError.Unknown("Incomplete session"))
            } else {
                val user = Mappers.user(gson.fromJson(json, UserDto::class.java))
                if (user == null) AppResult.Failure(AppError.Unknown("Unexpected sign-up response"))
                else AppResult.Success(SignUpOutcome.ConfirmationRequired(email))
            }
        }

    override suspend fun sendPasswordReset(email: String): AppResult<Unit> =
        caller.callUnit(ApiSource.AUTH) { api.recover(EmailBody(email)) }

    override suspend fun signOut(): AppResult<Unit> {
        val token = sessions.currentAccessToken
        // Local sign-out always succeeds; revoking the refresh token server-side is best effort.
        sessions.clear()
        if (token != null) caller.callUnit(ApiSource.AUTH) { api.logout("Bearer $token") }
        return AppResult.Success(Unit)
    }
}
