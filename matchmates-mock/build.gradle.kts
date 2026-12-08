// In-process mock server implementing the v1 contract and its edge cases, for development, tests and
// the demo app.
plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "ch.matchmates.mock"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

dependencies {
    api(project(":matchmates-sdk"))
    implementation(project(":matchmates-api"))
    implementation(libs.kotlinx.serialization.json)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            artifactId = "matchmates-mock"
            afterEvaluate { from(components["release"]) }
        }
    }
}
