plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "ch.matchmates.demo"
    compileSdk = 37 // Compose 1.12 needs 37; the libraries stay at 36
    defaultConfig {
        applicationId = "ch.matchmates.demo"
        minSdk = 26
        targetSdk = 36
        // Sent as `User-Agent: RacketSports/1.4.0 (212)`.
        versionName = "1.4.0"
        versionCode = 212
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":matchmates-sdk"))
    implementation(project(":matchmates-mock"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
}
