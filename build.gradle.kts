plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.openapi.generator) apply false
}

// Coordinates of the published libraries (JitPack rewrites the group to com.github.<owner>.<repo>).
allprojects {
    group = "ch.matchmates"
    version = providers.gradleProperty("matchmates.version").get()
}
