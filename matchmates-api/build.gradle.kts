import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

// The low-level client, generated from the official contract `openapi/openapi.yaml` with
// openapi-generator (Kotlin, OkHttp, kotlinx.serialization). The generated code is committed, so the
// build needs no generator. Regenerate with `scripts/generate.sh` after the contract changes.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.openapi.generator)
    `maven-publish`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api(libs.okhttp)
    api(libs.kotlinx.serialization.json)
}

val generatedDir = layout.buildDirectory.dir("openapi")

tasks.named<GenerateTask>("openApiGenerate") {
    generatorName.set("kotlin")
    // As a URI: the generator cannot resolve `$ref`s in paths with spaces.
    inputSpec.set(rootProject.file("openapi/openapi.yaml").toURI().toString())
    outputDir.set(generatedDir.get().asFile.path)
    packageName.set("ch.matchmates.api")
    library.set("jvm-okhttp4")
    validateSpec.set(false) // OpenAPI 3.1 type arrays (`[string, "null"]`) are fine for the generator.
    // `protocol` is a free-form object; `t` is a plain number.
    typeMappings.set(mapOf("object" to "JsonObject", "number" to "kotlin.Double"))
    importMappings.set(mapOf("JsonObject" to "kotlinx.serialization.json.JsonObject"))
    configOptions.set(
        mapOf(
            "serializationLibrary" to "kotlinx_serialization",
            "dateLibrary" to "string",
            "enumPropertyNaming" to "camelCase",
            "omitGradleWrapper" to "true",
            "sourceFolder" to "src/main/kotlin",
        ),
    )
    globalProperties.set(
        mapOf("apis" to "", "models" to "", "supportingFiles" to "", "apiTests" to "false", "modelTests" to "false"),
    )
}

/** Copies the generated sources into `src/main/kotlin`. */
tasks.register<Sync>("syncGeneratedApi") {
    dependsOn("openApiGenerate")
    from(generatedDir.map { it.dir("src/main/kotlin") })
    into("src/main/kotlin")
    // A JsonObject needs no contextual serializer.
    filter { line -> line.replace("@Contextual @SerialName(value = \"protocol\")", "@SerialName(value = \"protocol\")") }
}

publishing {
    publications {
        register<MavenPublication>("release") {
            artifactId = "matchmates-api"
            from(components["java"])
        }
    }
}
