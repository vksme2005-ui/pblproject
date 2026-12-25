
package com.twinview.app.core.di

import android.app.Application
import com.twinview.app.core.config.AppConfig
import com.twinview.app.core.logging.AndroidLogger

import com.twinview.app.core.logging.Logger
import com.twinview.app.core.network.HttpClients
import com.twinview.app.core.network.NetworkMonitor
import com.twinview.app.core.security.SecureSessionStore
import com.twinview.app.core.sync.DataChanges
import com.twinview.app.data.remote.ApiCaller
import com.twinview.app.data.remote.ErrorMapper
import com.twinview.app.data.remote.api.AuthApi
import com.twinview.app.data.remote.api.DinoApi
import com.twinview.app.data.remote.api.FunctionsApi
import com.twinview.app.data.remote.api.RestApi
import com.twinview.app.data.remote.api.StorageApi
import com.twinview.app.data.repository.AiRepositoryImpl
import com.twinview.app.data.repository.AssetRepositoryImpl
import com.twinview.app.data.repository.AuthRepositoryImpl
import com.twinview.app.data.repository.DinoRepositoryImpl
import com.twinview.app.data.repository.InspectionRepositoryImpl
import com.twinview.app.data.repository.MaintenanceRepositoryImpl
import com.twinview.app.data.repository.ProfileRepositoryImpl
import com.twinview.app.data.repository.RecognitionRepositoryImpl
import com.twinview.app.data.repository.ReportRepositoryImpl
import com.twinview.app.data.session.SessionManager
import com.twinview.app.domain.repository.AiRepository
import com.twinview.app.domain.repository.AssetRepository
import com.twinview.app.domain.repository.AuthRepository
import com.twinview.app.domain.repository.DinoRepository
import com.twinview.app.domain.repository.InspectionRepository
import com.twinview.app.domain.repository.MaintenanceRepository
import com.twinview.app.domain.repository.ProfileRepository
import com.twinview.app.domain.repository.RecognitionRepository
import com.twinview.app.domain.repository.ReportRepository
import com.twinview.app.domain.usecase.RegisterUseCase
import com.twinview.app.domain.usecase.ResetPasswordUseCase
import com.twinview.app.domain.usecase.SaveAssetUseCase
import com.twinview.app.domain.usecase.SaveInspectionUseCase
import com.twinview.app.domain.usecase.SaveMaintenanceUseCase
import com.twinview.app.domain.usecase.SendAiMessageUseCase
import com.twinview.app.domain.usecase.SignInUseCase
import com.twinview.app.imaging.android.CaptureProcessor
import com.twinview.app.imaging.android.CaptureStore
import com.twinview.app.imaging.android.MlKitOcrEngine
import com.twinview.app.imaging.android.NameplateService
import com.twinview.app.imaging.android.PipelineConfigLoader
import com.twinview.app.imaging.android.RecognitionSync
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Manual constructor-injection container: one instance per process,
 * created in TwinViewApp.
 *
 * Every dependency is created here exactly once, so the object graph
 * is explicit and testable without annotation processing.
 */
class AppContainer(app: Application) {

    // ---------------------------------------------------------
    // DINOv2 AI SERVICE
    // ---------------------------------------------------------

    // Separate HTTP client for the local DINOv2 FastAPI service.
    // Does not use Supabase API keys or authentication interceptors.
    private val dinoClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .build()
    }

    // DINOv2 Retrofit API.
    // Android emulator accesses the computer through 10.0.2.2.
    private val dinoApi: DinoApi by lazy {
        HttpClients.retrofit(
            "http://127.0.0.1:8000/",
            dinoClient
        ).create(DinoApi::class.java)
    }

    // DINOv2 repository.
    val dinoRepository: DinoRepository by lazy {
        DinoRepositoryImpl(dinoApi)
    }

    // ---------------------------------------------------------
    // APP CONFIGURATION
    // ---------------------------------------------------------

    val config: AppConfig = AppConfig.fromBuildConfig()
    val logger: Logger = AndroidLogger(verbose = config.httpLogging)
    val networkMonitor = NetworkMonitor(app)

    private val gson = HttpClients.gson
    private val errorMapper = ErrorMapper(gson)

    val dataChanges = DataChanges()

    private val caller = ApiCaller(
        config,
        errorMapper,
        logger,
        dataChanges
    )

    // ---------------------------------------------------------
    // SUPABASE NETWORK CLIENTS
    // ---------------------------------------------------------

    private val baseClient = HttpClients.base(config, logger)

    private val authApi: AuthApi =
        HttpClients.retrofit(config.baseUrl, baseClient)
            .create(AuthApi::class.java)

    val sessionManager = SessionManager(
        authApi,
        SecureSessionStore(app, gson, logger),
        logger
    )

    private val userClient =
        HttpClients.authenticated(baseClient, sessionManager)

    private val userRetrofit =
        HttpClients.retrofit(config.baseUrl, userClient)

    private val restApi: RestApi =
        userRetrofit.create(RestApi::class.java)

    private val storageApi: StorageApi =
        userRetrofit.create(StorageApi::class.java)

    private val functionsApi: FunctionsApi =
        HttpClients.retrofit(
            config.baseUrl,
            HttpClients.withReadTimeout(
                userClient,
                config.functionsTimeoutSeconds
            )
        ).create(FunctionsApi::class.java)

    // ---------------------------------------------------------
    // EXISTING REPOSITORIES
    // ---------------------------------------------------------

    val authRepository: AuthRepository =
        AuthRepositoryImpl(authApi, sessionManager, caller, gson)

    val profileRepository: ProfileRepository =
        ProfileRepositoryImpl(restApi, caller, sessionManager)

    val assetRepository: AssetRepository =
        AssetRepositoryImpl(
            restApi,
            storageApi,
            functionsApi,
            caller,
            sessionManager,
            config,
            logger
        )

    val inspectionRepository: InspectionRepository =
        InspectionRepositoryImpl(restApi, functionsApi, caller)

    val maintenanceRepository: MaintenanceRepository =
        MaintenanceRepositoryImpl(restApi, caller)

    val aiRepository: AiRepository =
        AiRepositoryImpl(restApi, functionsApi, caller)

    val reportRepository: ReportRepository =
        ReportRepositoryImpl(
            restApi,
            storageApi,
            functionsApi,
            caller,
            config
        )

    // ---------------------------------------------------------
    // EXISTING USE CASES
    // ---------------------------------------------------------

    val signIn = SignInUseCase(authRepository)
    val register = RegisterUseCase(authRepository)
    val resetPassword = ResetPasswordUseCase(authRepository)

    val saveAsset = SaveAssetUseCase(assetRepository)
    val saveMaintenance = SaveMaintenanceUseCase(maintenanceRepository)
    val saveInspection = SaveInspectionUseCase(inspectionRepository)

    val sendAiMessage = SendAiMessageUseCase(aiRepository)

    // ---------------------------------------------------------
    // EXISTING MACHINE RECOGNITION
    // ---------------------------------------------------------

    // Milestone 1: On-device recognition pipeline.
    val pipelineConfig by lazy {
        PipelineConfigLoader.load(app, logger)
    }

    val captureStore by lazy {
        CaptureStore(app.filesDir)
    }

    // Milestone 2: On-device OCR using ML Kit.
    val ocrEngine by lazy {
        MlKitOcrEngine()
    }

    val captureProcessor by lazy {
        CaptureProcessor(
            app,
            captureStore,
            pipelineConfig,
            logger,
            ocrEngine
        )
    }

    val nameplateService by lazy {
        NameplateService(captureStore)
    }

    // Milestone 3: Recognition sessions and photos in Supabase.
    val recognitionRepository: RecognitionRepository by lazy {
        RecognitionRepositoryImpl(
            restApi,
            storageApi,
            functionsApi,
            caller,
            sessionManager,
            config,
            gson
        )
    }

    val recognitionSync by lazy {
        RecognitionSync(
            captureStore,
            recognitionRepository,
            nameplateService,
            pipelineConfig,
            gson
        )
    }
}
