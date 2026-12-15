plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.psl.lab"
    compileSdk = 35
    buildToolsVersion = "35.0.1"

    defaultConfig {
        applicationId = "com.psl.lab"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1-day1"
        // Phones only: LiteRT-LM ships arm64/x86_64 libs, and dropping other ABIs roughly halves the APK.
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Two on-device LLM runtimes behind ai.LlmEngine; the model file's extension picks one (ai.Runtime).
    // MediaPipe LLM Inference: .task / .bin bundles (Gemma 3, Qwen 2.5).
    implementation("com.google.mediapipe:tasks-genai:0.10.24")
    // LiteRT-LM: .litertlm models (Qwen 3.5, Gemma 3n). 0.17+ needs Kotlin 2.3+.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
