package com.twinview.app.data.repository

import com.twinview.app.core.config.AppConfig
import com.twinview.app.core.config.Buckets
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.FunctionsApi
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.api.StorageApi
import com.twinview.app.data.remote.dto.ChatRequestDto
import com.twinview.app.data.remote.dto.PrefixesBody
import com.twinview.app.data.remote.dto.SignUrlBody
import com.twinview.app.data.remote.eq
import com.twinview.app.domain.model.AiChatReply
import com.twinview.app.domain.model.AiConversation
import com.twinview.app.domain.model.AiMessage
import com.twinview.app.domain.model.AiProviderId
import com.twinview.app.domain.model.AiProvidersConfig
import com.twinview.app.domain.model.DashboardSummary
import com.twinview.app.domain.model.Report
import com.twinview.app.domain.model.ReportRequest
import com.twinview.app.domain.repository.AiRepository
import com.twinview.app.domain.repository.ReportRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap
import com.twinview.app.domain.result.map

class AiRepositoryImpl(
    private val rest: RestApi,
    private val functions: FunctionsApi,
    private val caller: ApiCaller,
) : AiRepository {

    override suspend fun providers(): AppResult<AiProvidersConfig> =
        caller.call(ApiSource.FUNCTIONS) { functions.providers() }.flatMap { env ->
            env.data?.let { AppResult.Success(Mappers.providers(it)) } ?: AppResult.Failure(AppError.Unknown("Empty response"))
        }

    override suspend fun listConversations(): AppResult<List<AiConversation>> =
        caller.call(ApiSource.REST) { rest.conversations() }.many(Mappers::conversation)

    override suspend fun listMessages(conversationId: String): AppResult<List<AiMessage>> =
        caller.call(ApiSource.REST) { rest.messages(eq(conversationId)) }.many(Mappers::message)

    override suspend fun sendMessage(conversationId: String?, assetId: String?, message: String, provider: AiProviderId?): AppResult<AiChatReply> =
        caller.call(ApiSource.FUNCTIONS) { functions.chat(ChatRequestDto(message, conversationId, assetId, provider?.wire)) }
            .flatMap { env ->
                env.data?.let(Mappers::chatReply)?.let { AppResult.Success(it) }
                    ?: AppResult.Failure(AppError.Unknown("Malformed AI response"))
            }

    override suspend fun deleteConversation(id: String): AppResult<Unit> =
        caller.callUnit(ApiSource.REST) { rest.deleteConversation(eq(id)) }
}

class ReportRepositoryImpl(
    private val rest: RestApi,
    private val storage: StorageApi,
    private val functions: FunctionsApi,
    private val caller: ApiCaller,
    private val config: AppConfig,
) : ReportRepository {

    override suspend fun dashboardSummary(): AppResult<DashboardSummary> =
        caller.call(ApiSource.REST) { rest.dashboardSummary() }.map(Mappers::dashboard)

    override suspend fun listReports(): AppResult<List<Report>> =
        caller.call(ApiSource.REST) { rest.reports() }.many(Mappers::report)

    override suspend fun generateReport(request: ReportRequest): AppResult<Report> =
        caller.call(ApiSource.FUNCTIONS) { functions.generateReport(Mappers.reportRequest(request)) }.flatMap { env ->
            env.data?.let(Mappers::report)?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.Unknown("Empty response"))
        }

    override suspend fun downloadUrl(report: Report): AppResult<String> {
        val path = report.storagePath ?: return AppResult.Failure(AppError.NotFound)
        return caller.call(ApiSource.STORAGE) {
            storage.sign(Buckets.REPORTS, encodePath(path), SignUrlBody(config.signedUrlTtlSeconds))
        }.flatMap { dto ->
            dto.signedUrl?.let { AppResult.Success(config.supabaseUrl + "/storage/v1" + it + "&download=" + report.title.toFileName()) }
                ?: AppResult.Failure(AppError.Unknown("No signed URL"))
        }
    }

    override suspend fun deleteReport(report: Report): AppResult<Unit> {
        val result = caller.callUnit(ApiSource.REST) { rest.deleteReport(eq(report.id)) }
        if (result is AppResult.Success && report.storagePath != null) {
            caller.call(ApiSource.STORAGE) { storage.delete(Buckets.REPORTS, PrefixesBody(listOf(report.storagePath))) }
        }
        return result
    }

    private fun String.toFileName(): String =
        java.net.URLEncoder.encode(replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "report" } + ".csv", "UTF-8")
}
