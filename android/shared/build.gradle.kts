// Shared building blocks for every Huzro app: AI provider clients and settings (keys encrypted with Android Keystore),
// the green-and-white UI kit with the Zuro guide, and the English/Indonesian strings. Open source (AGPL-3.0).
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "id.huzro.shared"
    compileSdk = 35
    defaultConfig { minSdk = 33 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    api(project(":core"))
    api(libs.coroutines.android)
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.material3)
    api("androidx.compose.material:material-icons-core")
}
