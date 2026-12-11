import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

/**
 * Supabase settings are read from (in order): android/local.properties, Gradle properties,
 * environment variables. Only the project URL and the *anon* (publishable) key belong in the
 * APK; the anon key is public by design and every table is protected by Row Level Security.
 * AI provider keys and the service-role key must NEVER be added here - they live only as
 * Supabase Edge Function secrets.
 */
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun secret(name: String): String =
    (localProps.getProperty(name) ?: providers.gradleProperty(name).orNull ?: System.getenv(name) ?: "")
        .trim()

android {
    namespace = "com.twinview.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.twinview.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "2.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "SUPABASE_URL", "\"${secret("SUPABASE_URL")}\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"${secret("SUPABASE_ANON_KEY")}\"")
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "HTTP_LOGGING", "true")
        }
        release {
            buildConfigField("boolean", "HTTP_LOGGING", "false")
            optimization {
                enable = false
            }
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    // Native code (OpenCV) ships for 64-bit ARM devices and the x86_64 emulator only.
    // - Development builds: one APK per ABI (Android Studio installs the one matching the device).
    // - Release: distribute as an Android App Bundle (bundleRelease); the excludes below keep the
    //   unsupported OpenCV ABIs out of the bundle as well.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }
    packaging {
        jniLibs {
            excludes += setOf("lib/armeabi-v7a/**", "lib/x86/**")
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.navigation.fragment.ktx)
    implementation(libs.androidx.navigation.ui.ktx)
    implementation(libs.material)

    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.gson)

    implementation(libs.coil)

    // Machine recognition, Milestone 1: on-device image processing.
    implementation(libs.opencv)
    // Bundled model (no model download). No Firebase project/config; ML Kit itself brings the small
    // firebase-components/encoders DI libraries + datatransport telemetry (see docs/PHASE2_BATCH1_REPORT.md).
    // Adds ~12-13 MB per ABI (native OCR library ~11 MB + models).
    implementation(libs.mlkit.text.recognition)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}
