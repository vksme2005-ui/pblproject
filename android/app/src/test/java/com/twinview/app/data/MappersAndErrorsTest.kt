package com.twinview.app.data

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.twinview.app.R
import com.twinview.app.data.mapper.Mappers
import com.twinview.app.data.remote.ApiSource
import com.twinview.app.data.remote.ErrorMapper
import com.twinview.app.data.remote.dto.AssetDto
import com.twinview.app.data.remote.dto.ChatResponseDto
import com.twinview.app.data.remote.dto.EnvelopeDto
import com.twinview.app.data.remote.dto.InspectionDto
import com.twinview.app.data.remote.dto.MaintenanceDto
import com.twinview.app.domain.model.*
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.ConflictReason
import com.twinview.app.ui.common.backendReadinessMessageRes
import com.twinview.app.domain.validation.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalDate

class MappersAndErrorsTest {
    private val gson: Gson = GsonBuilder().serializeNulls().create()
    private val errors = ErrorMapper(gson)

    @Test fun assetFromPostgrestJson() {
        val json = """{"id":"a1","owner_id":"u1","name":"CNC Mill","category":"cnc_machine","serial_number":"SN-1",
            "installation_date":"2024-03-01","status":"under_maintenance","criticality":"high",
            "specifications":{"Power":5.0,"Voltage":"415 V","Ratio":1.5},
            "created_at":"2026-12-08T10:15:30.123456+00:00","updated_at":"2026-12-08T10:15:30Z"}"""
        val a = Mappers.asset(gson.fromJson(json, AssetDto::class.java))!!
        assertEquals(AssetStatus.UNDER_MAINTENANCE, a.status)
        assertEquals(Criticality.HIGH, a.criticality)
        assertEquals(LocalDate.of(2024, 3, 1), a.installationDate)
        assertEquals("5", a.specifications["Power"])
        assertEquals("1.5", a.specifications["Ratio"])
        assertEquals(Instant.parse("2026-12-08T10:15:30.123456Z"), a.createdAt)
    }

    @Test fun rowsWithoutIdAreDropped() {
        assertNull(Mappers.asset(gson.fromJson("{}", AssetDto::class.java)))
    }

    @Test fun assetWriteNeverContainsOwnerAndSerializesNullsForPatch() {
        val input = AssetInput("Pump", null, null, null, "S1", null, null, AssetStatus.ACTIVE, Criticality.LOW, emptyMap(), null)
        val json = gson.toJson(Mappers.assetWrite(input))
        assertFalse(json.contains("owner_id"))
        assertTrue(json.contains("\"manufacturer\":null"))
        assertTrue(json.contains("\"status\":\"active\""))
    }

    @Test fun inspectionWithEmbeddedAssetName() {
        val json = """{"id":"i1","asset_id":"a1","inspected_at":"2026-12-01T08:00:00+05:30","condition":"poor",
            "checklist":[{"item":"Guards","ok":false},{"item":null,"ok":true}],"ai_provider":"anthropic","assets":{"name":"Pump 7"}}"""
        val i = Mappers.inspection(gson.fromJson(json, InspectionDto::class.java))!!
        assertEquals("Pump 7", i.assetName)
        assertEquals(1, i.checklist.size)
        assertEquals(AiProviderId.ANTHROPIC, i.aiProvider)
        assertEquals(Instant.parse("2026-12-01T02:30:00Z"), i.inspectedAt)
    }

    @Test fun maintenanceRoundTrip() {
        val input = MaintenanceInput("a1", "i1", MaintenanceType.CORRECTIVE, MaintenanceStatus.COMPLETED, "Seal",
            null, "Ravi", LocalDate.of(2026, 12, 1), null, BigDecimal("1200.50"), 45)
        val w = gson.toJson(Mappers.maintenanceWrite(input))
        assertTrue(w.contains("\"inspection_id\":\"i1\""))
        assertTrue(w.contains("\"cost\":\"1200.50\""))
        val back = Mappers.maintenance(gson.fromJson("""{"id":"m1","asset_id":"a1","maintenance_type":"corrective",
            "status":"completed","title":"Seal","cost":1200.5,"performed_on":"2026-12-01","downtime_minutes":45}""", MaintenanceDto::class.java))!!
        assertEquals(BigDecimal("1200.5"), back.cost)
        assertEquals(45, back.downtimeMinutes)
    }

    @Test fun chatEnvelope() {
        val json = """{"data":{"conversation_id":"c1",
            "user_message":{"id":"m1","role":"user","content":"hi","created_at":"2026-12-08T00:00:00Z"},
            "assistant_message":{"id":"m2","role":"assistant","content":"Hello","provider":"groq","model":"llama"},
            "usage":{"provider":"groq","model":"llama"}}}"""
        val type = com.google.gson.reflect.TypeToken.getParameterized(EnvelopeDto::class.java, ChatResponseDto::class.java).type
        val env: EnvelopeDto<ChatResponseDto> = gson.fromJson(json, type)
        val reply = Mappers.chatReply(env.data!!)!!
        assertEquals("c1", reply.conversationId)
        assertEquals(AiRole.ASSISTANT, reply.assistantMessage.role)
        assertEquals(AiProviderId.GROQ, reply.provider)
    }

    @Test fun dashboardRpc() {
        val o = gson.fromJson("""{"total_assets":3,"active_assets":2,"attention_assets":1,"inactive_assets":0,
            "inspections_30d":4,"maintenance_overdue":1,"maintenance_due_14d":2,"ai_requests_30d":9,
            "status_breakdown":{"active":2,"faulty":1},
            "recent_activity":[{"kind":"inspection","id":"i1","asset_name":"Pump","detail":"fair","at":"2026-12-08T10:00:00+00:00"}]}""",
            JsonObject::class.java)
        val d = Mappers.dashboard(o)
        assertEquals(3, d.totalAssets)
        assertEquals(1, d.statusBreakdown[AssetStatus.FAULTY])
        assertEquals("Pump", d.recentActivity.single().assetName)
        assertEquals(0, Mappers.dashboard(JsonObject()).totalAssets)
    }

    @Test fun authErrors() {
        assertEquals(AppError.Rejected("Invalid login credentials"),
            errors.fromHttp(400, """{"code":400,"error_code":"invalid_credentials","msg":"Invalid login credentials"}""", ApiSource.AUTH))
        assertEquals(AppError.Rejected("Invalid login credentials"),
            errors.fromHttp(400, """{"error":"invalid_grant","error_description":"Invalid login credentials"}""", ApiSource.AUTH))
        val conflict = errors.fromHttp(422, """{"error_code":"user_already_exists","msg":"User already registered"}""", ApiSource.AUTH)
        assertEquals(ConflictReason.EMAIL_IN_USE, (conflict as AppError.Conflict).reason)
        val weak = errors.fromHttp(422, """{"error_code":"weak_password","msg":"x"}""", ApiSource.AUTH)
        assertTrue((weak as AppError.Validation).fields.containsKey(Field.PASSWORD))
        assertTrue(errors.fromHttp(429, null, ApiSource.AUTH) is AppError.RateLimited)
    }

    @Test fun restErrors() {
        val dup = errors.fromHttp(409, """{"code":"23505","message":"duplicate key value violates unique constraint \"assets_serial_unique_per_owner\""}""", ApiSource.REST)
        assertEquals(ConflictReason.DUPLICATE_SERIAL, (dup as AppError.Conflict).reason)
        assertEquals(AppError.Forbidden, errors.fromHttp(403, """{"code":"42501","message":"new row violates row-level security policy"}""", ApiSource.REST))
        assertEquals(AppError.Unauthorized, errors.fromHttp(401, """{"code":"PGRST301","message":"JWT expired"}""", ApiSource.REST))
        assertTrue(errors.fromHttp(500, "<html>oops</html>", ApiSource.REST) is AppError.Server)
    }

    @Test fun functionErrors() {
        val rl = errors.fromHttp(429, """{"error":{"code":"ai_daily_limit_reached","message":"Daily AI request limit (100) reached."}}""", ApiSource.FUNCTIONS)
        assertEquals("Daily AI request limit (100) reached.", (rl as AppError.RateLimited).detail)
        assertTrue(errors.fromHttp(503, """{"error":{"code":"ai_not_configured","message":"No AI provider"}}""", ApiSource.FUNCTIONS) is AppError.BackendNotReady)
        assertTrue(errors.fromHttp(502, """{"error":{"code":"ai_unavailable","message":"down"}}""", ApiSource.FUNCTIONS) is AppError.ServiceUnavailable)
        assertTrue(errors.fromHttp(422, """{"error":{"code":"validation_failed","message":"message is required."}}""", ApiSource.FUNCTIONS) is AppError.Rejected)
    }

    @Test fun backendReadinessErrorsNameTheMissingPrerequisite() {
        assertEquals(R.string.error_backend_schema_not_ready, backendReadinessMessageRes("[PGRST205] missing table"))
        assertEquals(R.string.error_backend_function_not_ready, backendReadinessMessageRes("[NOT_FOUND] Function not found"))
        assertEquals(R.string.error_backend_storage_not_ready, backendReadinessMessageRes("[Bucket not found]"))
        assertEquals(R.string.error_backend_ai_not_ready, backendReadinessMessageRes("[ai_not_configured] no provider key"))
    }

    @Test fun missingBackendObjectsAreNotReportedAsMissingRecords() {
        // Exact bodies captured from the un-migrated TwinView 2.0 project.
        val table = errors.fromHttp(404, """{"code":"PGRST205","details":null,"hint":null,"message":"Could not find the table 'public.assets' in the schema cache"}""", ApiSource.REST)
        assertEquals(AppError.BackendNotReady("[PGRST205] Could not find the table 'public.assets' in the schema cache"), table)
        val rpc = errors.fromHttp(404, """{"code":"PGRST202","details":"Searched for the function public.dashboard_summary","hint":null,"message":"Could not find the function public.dashboard_summary without parameters in the schema cache"}""", ApiSource.REST)
        assertTrue(rpc is AppError.BackendNotReady)
        val fn = errors.fromHttp(404, """{"code":"NOT_FOUND","message":"Requested function was not found"}""", ApiSource.FUNCTIONS)
        assertEquals(AppError.BackendNotReady("[NOT_FOUND] Requested function was not found"), fn)
        val bucket = errors.fromHttp(400, """{"statusCode":"404","error":"Bucket not found","message":"Bucket not found"}""", ApiSource.STORAGE)
        assertTrue(bucket is AppError.BackendNotReady)
        // A TwinView function's own 404 (row hidden by RLS / deleted) is still NotFound.
        assertEquals(AppError.NotFound, errors.fromHttp(404, """{"error":{"code":"conversation_not_found","message":"Conversation not found."}}""", ApiSource.FUNCTIONS))
        // PostgREST 404 without a schema code (e.g. empty body) stays NotFound.
        assertEquals(AppError.NotFound, errors.fromHttp(404, "", ApiSource.REST))
    }

    @Test fun errorInfoForLogs() {
        assertEquals("[PGRST205] Could not find x", errors.info("""{"code":"PGRST205","message":"Could not find x"}""").describe())
        assertEquals("[invalid_credentials] Invalid login credentials", errors.info("""{"code":400,"error_code":"invalid_credentials","msg":"Invalid login credentials"}""").describe())
        assertEquals("[ai_daily_limit_reached] limit", errors.info("""{"error":{"code":"ai_daily_limit_reached","message":"limit"}}""").describe())
        val groq = errors.info("""{"error":{"code":"provider_unavailable","message":"Groq Vision rejected or could not process this request.","details":{"provider_status":503,"provider_code":"rate_limit_exceeded","stage":"visual_assessment"}}}""")
        assertEquals(503, groq.providerStatus)
        assertEquals("rate_limit_exceeded", groq.providerCode)
        assertEquals("visual_assessment", groq.providerStage)
        assertTrue(groq.describe().contains("[provider HTTP 503/rate_limit_exceeded/visual_assessment]"))
        assertEquals("[invalid_grant] bad", errors.info("""{"error":"invalid_grant","error_description":"bad"}""").describe())
        assertEquals("<html>gateway</html>", errors.info("<html>gateway</html>").describe())
        assertEquals("(no error body)", errors.info(null).describe())
        assertEquals(300, errors.info("""{"message":"${"x".repeat(1000)}"}""").message!!.length)
    }

    @Test fun exceptions() {
        assertTrue(errors.fromException(SocketTimeoutException()) is AppError.Timeout)
        assertTrue(errors.fromException(IOException("offline")) is AppError.Network)
        assertTrue(errors.fromException(IllegalStateException("x")) is AppError.Unknown)
    }
}
