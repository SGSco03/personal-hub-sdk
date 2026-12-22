plugins {
    id("org.jetbrains.kotlin.jvm") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21" apply false
}

// The version lives in ../version.properties (GIT_AND_CI.md §3).
val sdkVersion = java.util.Properties().apply { file("../version.properties").inputStream().use { load(it) } }.getProperty("sdk.version")

allprojects {
    group = "dev.personalhub.sdk"
    version = sdkVersion
}
