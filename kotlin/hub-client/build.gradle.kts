import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The Personal Hub app API for Android and the JVM. Apps use it with includeBuild("hub-sdk/kotlin")
// and implementation("dev.personalhub.sdk:hub-client").
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// The SDK's version, readable at runtime (HubSdk.VERSION) and checked against version.properties.
val generated = layout.buildDirectory.dir("generated/version")
val writeVersion by tasks.registering {
    val v = project.version.toString()
    inputs.property("version", v)
    outputs.dir(generated)
    doLast {
        val f = generated.get().file("dev/personalhub/sdk/Version.kt").asFile
        f.parentFile.mkdirs()
        f.writeText("package dev.personalhub.sdk\n\ninternal const val GENERATED_VERSION: String = \"$v\"\n")
    }
}
kotlin.sourceSets["main"].kotlin.srcDir(writeVersion)

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    // A local HTTPS server with a CA made up for each run: checks the real OkHttp transport and the pinning.
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}

tasks.test {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // One line with the totals, for the CI log (ci-logs branch).
    addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun beforeTest(testDescriptor: TestDescriptor) {}
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {}
        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent == null) {
                println("Kotlin tests: ${result.testCount} run, ${result.successfulTestCount} passed, ${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
            }
        }
    })
    // The conformance cases live at the root of the repository.
    systemProperty("conformance.dir", rootProject.file("../conformance").absolutePath)
    systemProperty("sdk.versionFile", rootProject.file("../version.properties").absolutePath)
}
