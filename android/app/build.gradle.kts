import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "id.huzro.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "id.huzro.app"
        minSdk = 33          // Android 13+
        targetSdk = 35
        versionCode = 17
        versionName = "0.13.0"
        // Real Android phones only need ARM; x86 (emulator) libraries are dropped so the APK is much smaller.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Two products from one codebase: "app" (Huzro) and "legacy" (+ Legacy & Digital World).
    flavorDimensions += "edition"
    productFlavors {
        create("app") {
            dimension = "edition"
            resValue("string", "app_name", "Huzro")
            buildConfigField("boolean", "LEGACY", "false")
        }
        create("legacy") {
            dimension = "edition"
            applicationId = "id.huzro.legacy"
            versionNameSuffix = "-legacy"
            resValue("string", "app_name", "Huzro Legacy")
            buildConfigField("boolean", "LEGACY", "true")
        }
    }

    // Fixed signing key: an APK update can replace the previous version without uninstalling.
    // Release signing is read from keystore.properties (not committed). Without it, release builds are unsigned.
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
            // R8: shrink + obfuscate (makes decompiling harder, per the Terms) + strip unused code.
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
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.java.websocket)
    implementation(libs.mlkit.text)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    // Installs the ahead-of-time compile profiles shipped by Compose and this app on first launch.
    // Without the Play Store there are no cloud profiles, so this is what keeps first launches and scrolling smooth.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.compose.material:material-icons-core")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Universal wearable senses: one API for every brand (Samsung Health, Fitbit, Zepp/Amazfit, Mi, Google Fit, etc.).
    implementation("androidx.health.connect:connect-client:1.1.0-alpha11")
}
