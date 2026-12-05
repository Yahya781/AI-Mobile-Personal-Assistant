import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// API key lives in local.properties (git-ignored):  ANTHROPIC_API_KEY=sk-ant-...
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.mobileagent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mobileagent"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        buildConfigField(
            "String", "ANTHROPIC_API_KEY",
            "\"${localProps.getProperty("ANTHROPIC_API_KEY", "")}\""
        )
        // Later point this at your own proxy (e.g. a Cloudflare Worker) so the key leaves the APK.
        buildConfigField(
            "String", "ANTHROPIC_BASE_URL",
            "\"${localProps.getProperty("ANTHROPIC_BASE_URL", "https://api.anthropic.com")}\""
        )
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Offline speech engine used only to spot the wake word "Friday".
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}
