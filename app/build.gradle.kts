import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.localside.ai"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.localside.ai"
        minSdk = 26
        targetSdk = 36
        versionCode = 32
        versionName = "2.0.0-beta.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        // Play Store 64-bit ARM64 target for LiteRT-LM on-device inference
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (keystorePropsFile.exists()) {
            create("release") {
                val storeFilePath = keystoreProps.getProperty("storeFile").orEmpty()
                if (storeFilePath.isNotBlank()) {
                    storeFile = rootProject.file(storeFilePath)
                }
                storePassword = keystoreProps.getProperty("storePassword").orEmpty()
                keyAlias = keystoreProps.getProperty("keyAlias").orEmpty()
                keyPassword = keystoreProps.getProperty("keyPassword").orEmpty()
            }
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
            signingConfigs.findByName("release")?.let { releaseSigning ->
                signingConfig = releaseSigning
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required by LiteRT-LM Backend.NPU(nativeLibraryDir) so libLiteRtDispatch_GoogleTensor.so
            // is extracted to disk on install (LiteRT 2.5.0 .so libraries remain 16 KB ELF-aligned)
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // Google AI Edge LiteRT-LM (CPU XNNPACK + GPU OpenCL/Vulkan + NPU dispatch)
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    // Google Tensor NPU runtime (used automatically on Pixel Tensor G5/G6; safely bypassed on non-Pixel devices)
    implementation("com.google.ai.edge.litert:litert-npu-runtime-google-tensor:2.5.0")

    // Jetpack Compose & Material 3 (aligned with compileSdk 36 / AGP 8.13.2)
    val composeBom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // AndroidX Core, Lifecycle, Activity
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.documentfile:documentfile:1.1.0")

    // Google Play In-App Review API & Fused Location (fast indoor/outdoor GPS)
    implementation("com.google.android.play:review-ktx:2.0.2")
    implementation("com.google.android.gms:play-services-location:21.3.0")

    // Offline PDF text extraction (Apache 2.0)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")

    // Coroutines, WorkManager & Networking for resumable downloads and v2 scheduled jobs
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
