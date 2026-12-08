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
    compileSdk = 37

    defaultConfig {
        applicationId = "tr.jarvis"
        minSdk = 25
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "armeabi-v7a" }
        buildConfigField("String", "GEMINI_API_KEY", "\"${localProps.getProperty("GEMINI_API_KEY", "")}\"")
        // PIN for unlocking Jarvis and (later) leaving kiosk mode; set by the user in local.properties.
        buildConfigField("String", "JARVIS_PIN", "\"${localProps.getProperty("JARVIS_PIN", "")}\"")
        // Gmail for sending/reading mail: address + 16-char app password (quotes/spaces in the file are ignored).
        fun prop(k: String) = localProps.getProperty(k, "").trim().trim('"').trim()
        buildConfigField("String", "GMAIL_USER", "\"${prop("GMAIL_USER")}\"")
        buildConfigField("String", "GMAIL_KEY", "\"${prop("GMAIL_KEY").replace(" ", "")}\"")
        buildConfigField("String", "OWNER_EMAIL", "\"${prop("JARVIS_OWNER_EMAIL")}\"")
        buildConfigField("String", "OWNER_ICLOUD", "\"${prop("JARVIS_OWNER_ICLOUD")}\"")
    }

    buildFeatures { buildConfig = true }

    packaging {
        resources { excludes += setOf("META-INF/NOTICE.md", "META-INF/LICENSE.md", "META-INF/NOTICE", "META-INF/LICENSE") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.sun.mail:android-mail:1.6.8")
    implementation("com.sun.mail:android-activation:1.6.8")
}
