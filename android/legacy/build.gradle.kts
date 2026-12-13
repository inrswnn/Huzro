import java.util.Properties

// Huzro Legacy: preserve your memories and talk with your digital self. Open source (AGPL-3.0).
// No automation: no accessibility service, no notification access, no control of other apps.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "id.huzro.legacy"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.huzro.legacy"
        minSdk = 33          // Android 13+
        targetSdk = 35
        // Higher than the last "legacy" build of the combined app (18), so this installs as an update over it.
        versionCode = 19
        versionName = "0.15.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Release signing is read from keystore.properties (never committed). Without it, release builds are unsigned.
    val ksFile = rootProject.file("keystore.properties")
    val ks = Properties().also { p -> if (ksFile.exists()) ksFile.inputStream().use { p.load(it) } }
    signingConfigs {
        create("release") {
            if (ksFile.exists()) {
                storeFile = rootProject.file(ks.getProperty("storeFile"))
                storePassword = ks.getProperty("storePassword")
                keyAlias = ks.getProperty("keyAlias")
                keyPassword = ks.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (ksFile.exists()) signingConfig = signingConfigs.getByName("release")
        }
        debug { if (ksFile.exists()) signingConfig = signingConfigs.getByName("release") }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.activity.compose)
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
}
