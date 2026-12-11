package com.twinview.app.domain

import com.twinview.app.domain.model.*
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.AuthRepository
import com.twinview.app.domain.repository.SignUpOutcome
import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.usecase.AssetForm
import com.twinview.app.domain.usecase.AssetSearch
import com.twinview.app.domain.usecase.MaintenanceForm
import com.twinview.app.domain.usecase.RegisterUseCase
import com.twinview.app.domain.usecase.SaveAssetUseCase
import com.twinview.app.domain.usecase.SaveInspectionUseCase
import com.twinview.app.domain.usecase.SaveMaintenanceUseCase
import com.twinview.app.domain.usecase.SignInUseCase
import com.twinview.app.domain.validation.Field
import com.twinview.app.domain.validation.Issue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private val CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC)

private class FakeAuth : AuthRepository {
    override val currentUser = MutableStateFlow<User?>(null)
    var lastEmail: String? = null
    override suspend fun signIn(email: String, password: String): AppResult<User> {
        lastEmail = email
        return AppResult.Success(User("u1", email))
    }
    override suspend fun signUp(email: String, password: String, fullName: String): AppResult<SignUpOutcome> =
        AppResult.Success(SignUpOutcome.ConfirmationRequired(email))
    override suspend fun sendPasswordReset(email: String) = AppResult.Success(Unit)
    override suspend fun signOut() = AppResult.Success(Unit)
}

private class FakeAssets : AssetRepository {
    var created: AssetInput? = null
    var updatedId: String? = null
    private fun asset(id: String, i: AssetInput) = Asset(id, i.name, i.category, i.manufacturer, i.modelNumber, i.serialNumber,
        i.location, i.installationDate, i.status, i.criticality, i.specifications, i.notes, null, Instant.EPOCH, Instant.EPOCH)
    override suspend fun listAssets() = AppResult.Success(emptyList<Asset>())
    override suspend fun getAsset(id: String): AppResult<Asset> = AppResult.Failure(AppError.NotFound)
    override suspend fun createAsset(input: AssetInput): AppResult<Asset> { created = input; return AppResult.Success(asset("new", input)) }
    override suspend fun updateAsset(id: String, input: AssetInput): AppResult<Asset> { updatedId = id; return AppResult.Success(asset(id, input)) }
    override suspend fun updateStatus(id: String, status: AssetStatus): AppResult<Asset> = AppResult.Failure(AppError.NotFound)
    override suspend fun deleteAsset(id: String) = AppResult.Success(Unit)
    override suspend fun listCategories() = AppResult.Success(emptyList<AssetCategory>())
    override suspend fun listImages(assetId: String) = AppResult.Success(emptyList<AssetImage>())
    override suspend fun addImage(assetId: String, jpeg: ByteArray, width: Int, height: Int): AppResult<AssetImage> = AppResult.Failure(AppError.Forbidden)
    override suspend fun deleteImage(image: AssetImage) = AppResult.Success(Unit)
    override suspend fun imageUrl(storagePath: String) = AppResult.Success("https://x")
    override suspend fun listDocuments(assetId: String) = AppResult.Success(emptyList<AssetDocument>())
    override suspend fun addDocument(assetId: String, fileName: String, mimeType: String, bytes: ByteArray): AppResult<AssetDocument> = AppResult.Failure(AppError.Forbidden)
    override suspend fun deleteDocument(document: AssetDocument) = AppResult.Success(Unit)
    override suspend fun documentUrl(storagePath: String) = AppResult.Success("https://x")
    override suspend fun listTimeline(assetId: String) = AppResult.Success(emptyList<AssetTimelineEvent>())
    override suspend fun getIntelligenceSummary(assetId: String) = AppResult.Success(null)
    override suspend fun generateIntelligenceSummary(assetId: String): AppResult<AssetIntelligenceSummary> = AppResult.Failure(AppError.Forbidden)
}

private fun <T> AppResult<T>.fieldErrors(): Map<Field, Issue> =
    ((this as AppResult.Failure).error as AppError.Validation).fields

class UseCaseTest {
    @Test fun signInValidatesBeforeCallingServerAndNormalisesEmail() = runBlocking {
        val auth = FakeAuth()
        val bad = SignInUseCase(auth)("not-an-email", "")
        assertEquals(mapOf(Field.EMAIL to Issue.INVALID_EMAIL, Field.PASSWORD to Issue.REQUIRED), bad.fieldErrors())
        assertNull(auth.lastEmail)
        SignInUseCase(auth)("  Tech@Plant.IO ", "pw")
        assertEquals("tech@plant.io", auth.lastEmail)
    }

    @Test fun registerChecksAllFields() = runBlocking {
        val r = RegisterUseCase(FakeAuth())("", "x@y.io", "password", "different")
        val f = r.fieldErrors()
        assertEquals(Issue.REQUIRED, f[Field.FULL_NAME])
        assertEquals(Issue.PASSWORD_WEAK, f[Field.PASSWORD])
        assertEquals(Issue.PASSWORDS_DIFFER, f[Field.CONFIRM_PASSWORD])
        val ok = RegisterUseCase(FakeAuth())("Sreeni", "x@y.io", "turbine42", "turbine42")
        assertTrue((ok as AppResult.Success).data is SignUpOutcome.ConfirmationRequired)
    }

    @Test fun saveAssetValidatesAndTrims() = runBlocking {
        val repo = FakeAssets()
        val uc = SaveAssetUseCase(repo, CLOCK)
        val bad = uc(null, AssetForm(name = " ", serialNumber = "S1", installationDate = "2027-01-01", specifications = "oops"))
        val f = bad.fieldErrors()
        assertEquals(Issue.REQUIRED, f[Field.ASSET_NAME])
        assertEquals(Issue.DATE_IN_FUTURE, f[Field.INSTALLATION_DATE])
        assertEquals(Issue.INVALID_FORMAT, f[Field.SPECIFICATIONS])
        assertNull(repo.created)

        val ok = uc(null, AssetForm(name = " CNC Mill ", serialNumber = " SN-1 ", manufacturer = "  ", specifications = "Power: 5 kW"))
        assertTrue(ok is AppResult.Success)
        assertEquals("CNC Mill", repo.created!!.name)
        assertEquals("SN-1", repo.created!!.serialNumber)
        assertNull(repo.created!!.manufacturer)
        assertEquals(mapOf("Power" to "5 kW"), repo.created!!.specifications)

        uc("a1", AssetForm(name = "x", serialNumber = "y"))
        assertEquals("a1", repo.updatedId)
    }

    @Test fun maintenanceRules() {
        val uc = SaveMaintenanceUseCase(object : com.twinview.app.domain.repository.MaintenanceRepository {
            override suspend fun listRecords(assetId: String?) = AppResult.Success(emptyList<MaintenanceRecord>())
            override suspend fun getRecord(id: String): AppResult<MaintenanceRecord> = AppResult.Failure(AppError.NotFound)
            override suspend fun createRecord(input: MaintenanceInput): AppResult<MaintenanceRecord> = AppResult.Failure(AppError.NotFound)
            override suspend fun updateRecord(id: String, input: MaintenanceInput): AppResult<MaintenanceRecord> = AppResult.Failure(AppError.NotFound)
            override suspend fun deleteRecord(id: String) = AppResult.Success(Unit)
        }, CLOCK)
        val (_, e1) = uc.validate(MaintenanceForm(assetId = "a", title = "Seal", status = MaintenanceStatus.COMPLETED))
        assertEquals(Issue.REQUIRED, e1[Field.PERFORMED_ON])
        val (_, e2) = uc.validate(MaintenanceForm(assetId = "a", title = "Seal", performedOn = "2026-12-01", nextDueOn = "2026-11-01", cost = "-1", downtimeMinutes = "abc"))
        assertEquals(Issue.DATE_ORDER, e2[Field.NEXT_DUE_ON])
        assertEquals(Issue.NEGATIVE, e2[Field.COST])
        assertEquals(Issue.INVALID_NUMBER, e2[Field.DOWNTIME])
        val (_, e3) = uc.validate(MaintenanceForm(assetId = "a", title = "Seal", performedOn = "2026-12-20"))
        assertEquals(Issue.DATE_IN_FUTURE, e3[Field.PERFORMED_ON])
        val (ok, e4) = uc.validate(MaintenanceForm(assetId = "a", title = "Plan", status = MaintenanceStatus.SCHEDULED, nextDueOn = "2027-01-15", cost = "99.50"))
        assertTrue(e4.isEmpty())
        assertEquals(BigDecimal("99.50"), ok!!.cost)
        assertEquals(LocalDate.parse("2027-01-15"), ok.nextDueOn)
    }

    @Test fun inspectionConditionSuggestion() {
        assertNull(SaveInspectionUseCase.suggestCondition(listOf(ChecklistItem("a", null))))
        assertEquals(InspectionCondition.GOOD, SaveInspectionUseCase.suggestCondition(listOf(ChecklistItem("a", true))))
        val many = List(4) { ChecklistItem("i$it", false) }
        assertEquals(InspectionCondition.CRITICAL, SaveInspectionUseCase.suggestCondition(many))
    }

    @Test fun assetSearchMatchesSerialCaseInsensitivelyAndFiltersStatus() {
        fun a(name: String, serial: String, status: AssetStatus) = Asset(name, name, null, null, null, serial, "Bay 3", null,
            status, Criticality.MEDIUM, emptyMap(), null, null, Instant.EPOCH, Instant.EPOCH)
        val list = listOf(a("Pump", "PX-100", AssetStatus.ACTIVE), a("Lathe", "LT-9", AssetStatus.FAULTY))
        assertEquals(listOf("Pump"), AssetSearch.filter(list, "px-1", null).map { it.name })
        assertEquals(2, AssetSearch.filter(list, "bay", null).size)
        assertEquals(listOf("Lathe"), AssetSearch.filter(list, "", AssetStatus.FAULTY).map { it.name })
    }
}
