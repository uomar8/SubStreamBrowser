plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.substream.browser"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.substream.browser"
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 36
        versionCode = 148
        versionName = "2.8.0"

        ndk {
            // Single modern arm64-v8a ABI cuts APK size nearly in half for real Android phones
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty(
                    "robolectric.dependency.repo.url",
                    "https://maven-central.storage-download.googleapis.com/maven2/",
                )
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // AI-NOTE: Kotlin warnings fail the build (keeps the codebase at zero warnings).
        // If unavoidable, suppress locally: @Suppress("X") // AI-NOTE: reason
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(project(":core"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    // AI-NOTE: instrumented smoke tests (src/androidTest) — run on an emulator/device via scripts/smoke_test.sh
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    // Mozilla GeckoView (with native WebExtension support)
    implementation(libs.geckoview.omni)

    // AndroidX Media3 (ExoPlayer + HLS + DASH + RTSP + OkHttp + Compose)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui.compose)
    implementation(libs.media3.common.ktx)
    implementation(libs.media3.session)
    implementation(libs.media3.cast)
    implementation(libs.media3.ffmpeg.decoder)

    // On-Device Offline AI Translation (Google ML Kit ~30MB packs + LiteRT-LM 0.21.0)
    implementation(libs.mlkit.translate)
    implementation(libs.mlkit.text.recognition)
    implementation(libs.gms.media.enhancement)
    implementation(libs.litertlm.android)

    // On-Device Offline Voice-to-Subtitle (whisper.cpp prebuilt arm64-v8a AAR, 99 languages)
    implementation(libs.whisper.android)

    // Networking, JSON, Preferences, Torrents (sequential streaming)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.libtorrent4j)
    implementation(libs.libtorrent4j.android.arm64)
}
