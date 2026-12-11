package com.twinview.app.core.config

import com.twinview.app.BuildConfig

/** Centralized runtime configuration. Values come from BuildConfig (see app/build.gradle.kts). */
data class AppConfig(
    val supabaseUrl: String,
    val supabaseAnonKey: String,
    val httpLogging: Boolean,
    val connectTimeoutSeconds: Long = 15,
    val readTimeoutSeconds: Long = 30,
    /** AI calls may try several providers server-side; give them more time. */
    val functionsTimeoutSeconds: Long = 90,
    val signedUrlTtlSeconds: Int = 3600,
    val maxImageEdgePx: Int = 1600,
) {
    val isConfigured: Boolean
        get() = (supabaseUrl.startsWith("https://") || supabaseUrl.startsWith("http://")) && supabaseAnonKey.isNotBlank()

    /** Retrofit requires a valid base URL even when unconfigured; calls are blocked by ApiCaller. */
    val baseUrl: String get() = if (isConfigured) supabaseUrl.trimEnd('/') + "/" else "https://not-configured.invalid/"

    companion object {
        fun fromBuildConfig() = AppConfig(
            supabaseUrl = BuildConfig.SUPABASE_URL.trim().trimEnd('/'),
            supabaseAnonKey = BuildConfig.SUPABASE_ANON_KEY.trim(),
            httpLogging = BuildConfig.HTTP_LOGGING,
        )
    }
}

object Buckets {
    const val ASSET_IMAGES = "asset-images"
    const val INSPECTION_MEDIA = "inspection-media"
    const val REPORTS = "reports"
    /** Private bucket for machine-recognition photos (proposed migration 20261209001100). */
    const val RECOGNITION_IMAGES = "recognition-images"
    /** Private asset manuals and other supporting records (proposed profile migration). */
    const val ASSET_DOCUMENTS = "asset-documents"
}
