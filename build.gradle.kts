plugins {
    kotlin("multiplatform") version "2.5.0"
    `maven-publish`
}

// On JitPack, published as com.github.ghosalmartin.AnySubscripts, at the version of the tag or commit it builds; otherwise as
// io.github.ghosalmartin, for the local Maven repository and builds beside this one.
val jitpack = System.getenv("JITPACK") == "true"
group = if (jitpack) "com.github.ghosalmartin.AnySubscripts" else "io.github.ghosalmartin"
// RELEASE_VERSION is set by the release job, as 1.2.3, to publish that version to GitHub Packages.
version = System.getenv("RELEASE_VERSION") ?: System.getenv("VERSION")?.takeIf { jitpack } ?: "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

kotlin {
    explicitApi()
    jvmToolchain(17)

    jvm()
    iosArm64()
    iosSimulatorArm64()
    macosArm64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            // The trees' maps and lists, so a write copies a path through a container rather than all of it.
            implementation("org.jetbrains.kotlinx:kotlinx-collections-immutable:0.5.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
        all {
            languageSettings.optIn("kotlinx.coroutines.ExperimentalCoroutinesApi")
        }
    }
}

publishing {
    // GitHub Packages, where the release job publishes each version: see .github/release.sh.
    repositories {
        maven("https://maven.pkg.github.com/ghosalmartin/AnySubscripts") {
            name = "GitHubPackages"
            credentials {
                username = System.getenv("GITHUB_ACTOR")
                password = System.getenv("GITHUB_TOKEN")
            }
        }
    }
    publications.withType<MavenPublication> {
        pom {
            name.set("AnySubscripts")
            description.set("Routed streams, batch updates and atomic transactions over Any? trees, for Kotlin coroutines.")
            url.set("https://github.com/ghosalmartin/AnySubscripts")
        }
    }
}
