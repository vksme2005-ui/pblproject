package com.twinview.app.data.repository

import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.api.FunctionsApi
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.dto.InspectionSummaryRequestDto
import com.twinview.app.data.remote.eq
import com.twinview.app.domain.model.AiProviderId
import com.twinview.app.domain.model.Inspection
import com.twinview.app.domain.model.InspectionInput
import com.twinview.app.domain.model.InspectionSummaryResult
import com.twinview.app.domain.model.MaintenanceInput
import com.twinview.app.domain.model.MaintenanceRecord
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.repository.MaintenanceRepository
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap

private const val WITH_ASSET_NAME = "*,assets(name)"

class InspectionRepositoryImpl(
    private val rest: RestApi,
    private val functions: FunctionsApi,
    private val caller: ApiCaller,
) : InspectionRepository {

    override suspend fun listInspections(assetId: String?): AppResult<List<Inspection>> {
        val q = buildMap {
            put("select", WITH_ASSET_NAME)
            put("order", "inspected_at.desc")
            put("limit", "1000")
            assetId?.let { put("asset_id", eq(it)) }
        }
        return caller.call(ApiSource.REST) { rest.inspections(q) }.many(Mappers::inspection)
    }

    override suspend fun getInspection(id: String): AppResult<Inspection> =
        caller.call(ApiSource.REST) { rest.inspections(mapOf("select" to WITH_ASSET_NAME, "id" to eq(id))) }.single(Mappers::inspection)

    override suspend fun createInspection(input: InspectionInput): AppResult<Inspection> =
        caller.call(ApiSource.REST) { rest.insertInspection(WITH_ASSET_NAME, Mappers.inspectionWrite(input)) }.single(Mappers::inspection)

    override suspend fun deleteInspection(id: String): AppResult<Unit> =
        caller.callUnit(ApiSource.REST) { rest.deleteInspection(eq(id)) }

    override suspend fun generateAiSummary(inspectionId: String, provider: AiProviderId?): AppResult<InspectionSummaryResult> =
        caller.call(ApiSource.FUNCTIONS) { functions.inspectionSummary(InspectionSummaryRequestDto(inspectionId, provider?.wire)) }
            .flatMap { env ->
                val d = env.data
                if (d?.summary == null) AppResult.Failure(AppError.Unknown("Empty summary"))
                else AppResult.Success(InspectionSummaryResult(d.summary, AiProviderId.fromOrNull(d.provider), d.model))
            }
}

class MaintenanceRepositoryImpl(
    private val rest: RestApi,
    private val caller: ApiCaller,
) : MaintenanceRepository {

    override suspend fun listRecords(assetId: String?): AppResult<List<MaintenanceRecord>> {
        val q = buildMap {
            put("select", WITH_ASSET_NAME)
            put("order", "performed_on.desc.nullsfirst,created_at.desc")
            put("limit", "1000")
            assetId?.let { put("asset_id", eq(it)) }
        }
        return caller.call(ApiSource.REST) { rest.maintenance(q) }.many(Mappers::maintenance)
    }

    override suspend fun getRecord(id: String): AppResult<MaintenanceRecord> =
        caller.call(ApiSource.REST) { rest.maintenance(mapOf("select" to WITH_ASSET_NAME, "id" to eq(id))) }.single(Mappers::maintenance)

    override suspend fun createRecord(input: MaintenanceInput): AppResult<MaintenanceRecord> =
        caller.call(ApiSource.REST) { rest.insertMaintenance(WITH_ASSET_NAME, Mappers.maintenanceWrite(input)) }.single(Mappers::maintenance)

    override suspend fun updateRecord(id: String, input: MaintenanceInput): AppResult<MaintenanceRecord> =
        caller.call(ApiSource.REST) { rest.updateMaintenance(eq(id), WITH_ASSET_NAME, Mappers.maintenanceWrite(input)) }.single(Mappers::maintenance)

    override suspend fun deleteRecord(id: String): AppResult<Unit> =
        caller.callUnit(ApiSource.REST) { rest.deleteMaintenance(eq(id)) }
}
