plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    `maven-publish`
}

android {
    namespace = "ch.matchmates.sdk"
    compileSdk = 36
    defaultConfig {
        minSdk = 26 // phones; Wear OS needs 30 anyway
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isReturnDefaultValues = true
    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

dependencies {
    // Like `internal import` on iOS: apps never see the generated types.
    implementation(project(":matchmates-api"))
    api(libs.okhttp)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(project(":matchmates-mock"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)

    // On a device or emulator: the Keystore-backed store (`./gradlew :matchmates-sdk:connectedAndroidTest`).
    androidTestImplementation(project(":matchmates-mock"))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            artifactId = "matchmates-sdk"
            afterEvaluate { from(components["release"]) }
        }
    }
}
