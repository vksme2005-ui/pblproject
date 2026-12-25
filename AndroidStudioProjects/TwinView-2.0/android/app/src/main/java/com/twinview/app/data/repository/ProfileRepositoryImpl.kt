package com.twinview.app.data.repository

import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.dto.ProfileWriteDto
import com.twinview.app.data.remote.eq
import com.twinview.app.data.session.SessionManager
import com.twinview.app.domain.model.AiProviderId
import com.twinview.app.domain.model.Profile
import com.twinview.app.domain.repository.ProfileRepository
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap

class ProfileRepositoryImpl(
    private val rest: RestApi,
    private val caller: ApiCaller,
    private val sessions: SessionManager,
) : ProfileRepository {
    override suspend fun getProfile(): AppResult<Profile> =
        caller.call(ApiSource.REST) { rest.profiles() }.single(Mappers::profile)

    override suspend fun updateProfile(fullName: String, organization: String?, jobTitle: String?, preferred: AiProviderId?) =
        requireUser(sessions.currentUserId).flatMap { uid ->
            caller.call(ApiSource.REST) {
                rest.updateProfile(eq(uid), ProfileWriteDto(fullName.trim(), organization?.trim()?.ifEmpty { null },
                    jobTitle?.trim()?.ifEmpty { null }, preferred?.wire))
            }.single(Mappers::profile)
        }
}
