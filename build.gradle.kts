plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.serialization") version "2.4.21"
    id("dev.detekt") version "2.0.0-alpha.6"
    id("za.skadush.codegen") version "0.4.6"
    id("de.infix.testBalloon") version "1.1.0"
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
    implementation("org.flywaydb:flyway-core:13.12.2")
    runtimeOnly("org.flywaydb:flyway-database-postgresql:13.12.2")
    implementation("org.jetbrains.exposed:exposed-core:1.6.1")
    implementation("org.jetbrains.exposed:exposed-jdbc:1.6.1")
    // The kernel library. Mongo is excluded: Tier 1 is Postgres only, and nothing here touches the mongo package.
    implementation("za.skadush.framework:framework:0.9.0") { exclude(group = "org.mongodb") }
    runtimeOnly("org.slf4j:slf4j-jdk14:2.0.17")

    testImplementation("de.infix.testBalloon:testBalloon-framework-core:1.1.0")
    testImplementation("io.kotest:kotest-assertions-core-jvm:6.2.4")
    testImplementation("com.lemonappdev:konsist:0.17.3")
    // Stove owns the Postgres 18 container, the WireMock standing in for SendGrid, and the app under test.
    testImplementation("com.trendyol:stove-ktor:0.26.0")
    testImplementation("com.trendyol:stove-http:0.26.0")
    testImplementation("com.trendyol:stove-wiremock:0.26.0")
    testImplementation("com.trendyol:stove-postgres:0.26.0")
    testImplementation("io.ktor:ktor-server-test-host:$ktor")
    // TestBalloon 1.1.0 declares junit-platform 1.13.4; the launcher runs its engine.
    testRuntimeOnly("org.junit.platform:junit-platform-launcher:1.13.4")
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
