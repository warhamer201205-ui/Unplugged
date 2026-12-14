import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

android {
    namespace = "com.h_ide4pda.unplugged"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.h_ide4pda.unplugged"
        minSdk = 31
        targetSdk = 36
        versionCode = versionProps.getProperty("versionCode").trim().toInt()
        versionName = versionProps.getProperty("versionName").trim()
    }
    // The same release key and the same variables as GameCourier; the key is never in the repository.
    val releaseStore = System.getenv("GAMECOURIER_KS")?.takeIf { it.isNotEmpty() }
    signingConfigs {
        if (releaseStore != null) create("release") {
            storeFile = file(releaseStore)
            storePassword = System.getenv("GAMECOURIER_KS_PASS")
            keyAlias = System.getenv("GAMECOURIER_KS_ALIAS")?.takeIf { it.isNotEmpty() } ?: "gamecourier"
            keyPassword = System.getenv("GAMECOURIER_KEY_PASS")?.takeIf { it.isNotEmpty() } ?: storePassword
        }
    }
    buildTypes {
        // R8 stays off everywhere. Without the key the release APK is left unsigned.
        debug { isMinifyEnabled = false; isShrinkResources = false }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation(platform("androidx.compose:compose-bom:2026.03.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    testImplementation("junit:junit:4.13.2")
    // The Android stubs of org.json do nothing in unit tests.
    testImplementation("org.json:json:20231013")
}
