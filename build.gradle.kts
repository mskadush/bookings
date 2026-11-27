plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("dev.detekt") version "2.0.0-alpha.6"
    id("za.skadush.codegen") version "0.4.6"
    application
}

val ktor = "3.6.0"

dependencies {
    implementation(project(":api-model"))
    implementation("io.ktor:ktor-server-netty:$ktor")
    implementation("io.ktor:ktor-server-auth-jwt:$ktor")
    implementation("io.ktor:ktor-server-content-negotiation:$ktor")
    implementation("io.ktor:ktor-server-resources:$ktor")
    implementation("io.ktor:ktor-server-routing-openapi:$ktor")
    implementation("io.ktor:ktor-openapi-schema:$ktor")
    implementation("io.ktor:ktor-server-status-pages:$ktor")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktor")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("org.postgresql:postgresql:42.7.11")
    implementation("com.zaxxer:HikariCP:7.1.0")
    implementation("org.jetbrains.exposed:exposed-core:1.6.1")
    implementation("org.jetbrains.exposed:exposed-jdbc:1.6.1")
    // The kernel library. Mongo is excluded: Tier 1 is Postgres only, and nothing here touches the mongo package.
    implementation("za.skadush.framework:framework:0.9.0") { exclude(group = "org.mongodb") }
    runtimeOnly("org.slf4j:slf4j-jdk14:2.0.17")

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:$ktor")
    testImplementation("com.lemonappdev:konsist:0.17.3")
    testImplementation(platform("org.junit:junit-bom:5.13.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

application { mainClass.set("booking.MainKt") }

// Response classes are generated from the :api-model classes: the specs in src/codegenSpec/kotlin run against them,
// and the generated sources land in build/generated/codegen, which the plugin adds to main.
codegen {
    spec = "booking.specs.Specs"
    defaultPackage = "booking.generated"
    specJsonDir = layout.buildDirectory.dir("codegen/specs")
    specBaselineDir = layout.projectDirectory.dir("spec-baseline")
}

detekt { source.setFrom("src/main/kotlin") }

tasks.test {
    useJUnitPlatform()
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
