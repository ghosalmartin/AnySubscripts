plugins {
    kotlin("multiplatform") version "2.5.0"
    `maven-publish`
}

// On JitPack, published as com.github.ghosalmartin.AnySubscripts, at the version of the tag or commit it builds; otherwise as
// io.github.ghosalmartin, for the local Maven repository and builds beside this one.
val jitpack = System.getenv("JITPACK") == "true"
group = if (jitpack) "com.github.ghosalmartin.AnySubscripts" else "io.github.ghosalmartin"
version = System.getenv("VERSION")?.takeIf { jitpack } ?: "0.1.0-SNAPSHOT"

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
    publications.withType<MavenPublication> {
        pom {
            name.set("AnySubscripts")
            description.set("Routed streams, batch updates and atomic transactions over Any? trees, for Kotlin coroutines.")
            url.set("https://github.com/ghosalmartin/AnySubscripts")
        }
    }
}
