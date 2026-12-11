plugins {
    kotlin("multiplatform") version "2.0.20"
    `maven-publish`
}

group = "io.github.ghosalmartin"
version = "0.1.0-SNAPSHOT"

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
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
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
