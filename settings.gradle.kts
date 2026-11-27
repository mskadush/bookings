pluginManagement {
    // The codegen Gradle plugin is published to GitHub Packages and, locally, to mavenLocal. This block runs before
    // the rest of the script and cannot see its vals, so the credential lookup is repeated: keep it identical to
    // the one in dependencyResolutionManagement below.
    val ghUser = providers.gradleProperty("gh.user").orNull ?: System.getenv("GH_PACKAGES_USER")
    val ghToken = providers.gradleProperty("gh.token").orNull ?: System.getenv("GH_PACKAGES_TOKEN")
    repositories {
        mavenLocal()
        gradlePluginPortal()
        mavenCentral()
        if (!ghUser.isNullOrBlank() && !ghToken.isNullOrBlank()) {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/mskadush/codegen-ksp-gradle")
                credentials {
                    username = ghUser
                    password = ghToken
                }
            }
        }
    }
}

rootProject.name = "booking"

// Keep this lookup identical to the one in pluginManagement above.
// GitHub Packages is only added when both credentials are present: without them a lookup that falls through to it
// fails with a 401, which reads like a broken dependency rather than a missing token.
val ghUser = providers.gradleProperty("gh.user").orNull ?: System.getenv("GH_PACKAGES_USER")
val ghToken = providers.gradleProperty("gh.token").orNull ?: System.getenv("GH_PACKAGES_TOKEN")

dependencyResolutionManagement {
    repositories {
        // The kernel library: resolved only from mavenLocal (publishToMavenLocal in kotlin-framework) and the
        // kotlin-framework GitHub Packages repo, so its group never falls through to Central.
        exclusiveContent {
            val frameworkRepos = buildList<ArtifactRepository> {
                add(mavenLocal())
                if (!ghUser.isNullOrBlank() && !ghToken.isNullOrBlank()) {
                    add(
                        maven {
                            name = "FrameworkPackages"
                            url = uri("https://maven.pkg.github.com/mskadush/kotlin-framework")
                            credentials {
                                username = ghUser
                                password = ghToken
                            }
                        },
                    )
                }
            }
            forRepositories(*frameworkRepos.toTypedArray())
            filter { includeGroup("za.skadush.framework") }
        }
        mavenCentral()
        mavenLocal()
        if (!ghUser.isNullOrBlank() && !ghToken.isNullOrBlank()) {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/mskadush/codegen-ksp-gradle")
                credentials {
                    username = ghUser
                    password = ghToken
                }
            }
        } else {
            logger.warn(
                "GitHub Packages repository skipped: gh.user / gh.token (or GH_PACKAGES_USER / GH_PACKAGES_TOKEN) " +
                    "not set, so the framework and codegen resolve from mavenLocal only.",
            )
        }
    }
}

include(":api-model")
