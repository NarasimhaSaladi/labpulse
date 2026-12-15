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
        // versionCode = number of commits, so laptop and GitHub builds of the same commit match and newer
        // commits always install over older ones (Android refuses downgrades). Override: -Plabpulse.versionCode=N
        val commits = runCatching {
            providers.exec { commandLine("git", "rev-list", "--count", "HEAD") }.standardOutput.asText.get().trim().toInt()
        }.getOrDefault(1)
        versionCode = (findProperty("labpulse.versionCode") as String?)?.toInt() ?: commits
        versionName = (findProperty("labpulse.versionName") as String?) ?: "0.1.$commits"
        // Phones only by default (LiteRT-LM ships arm64/x86_64 libs; fewer ABIs = smaller APK).
        // Emulator tests: -Plabpulse.abis=x86_64
        ndk { abiFilters += ((findProperty("labpulse.abis") as String?) ?: "arm64-v8a").split(',').map { it.trim() } }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    lint {
        // androidx.lifecycle's lint detector crashes on Kotlin 2.3 code (IncompatibleClassChangeError, a lint bug).
        // We don't use LiveData, so this check has nothing to find.
        disable += "NullSafeMutableLiveData"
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

    // On-device tests (emulator in CI, or a USB phone): scripts/device-test.ps1
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
