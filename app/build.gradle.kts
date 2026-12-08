import java.util.Properties

plugins {
    id("com.android.application")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "tr.jarvis"
    compileSdk = 36

    defaultConfig {
        applicationId = "tr.jarvis"
        minSdk = 25
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "armeabi-v7a" }
        buildConfigField("String", "GEMINI_API_KEY", "\"${localProps.getProperty("GEMINI_API_KEY", "")}\"")
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
