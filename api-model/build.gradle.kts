// Wire types with no dependency on the app: specs and clients compile against this module alone.
plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("dev.detekt")
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
}

detekt { source.setFrom("src/main/kotlin") }
