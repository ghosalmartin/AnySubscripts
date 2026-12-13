plugins {
    kotlin("multiplatform")
    `maven-publish`
}

group = rootProject.group
version = rootProject.version

repositories {
    mavenCentral()
    maven("https://jitpack.io")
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
            api(project(":"))
            api("com.github.ghosalmartin.Lexicon:kotlin-lexicon:4f696245eb")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}

publishing {
    publications.withType<MavenPublication> {
        pom {
            name.set("AnySubscripts Lexicon")
            description.set("Address AnySubscripts stores and ponds with Lexicon tags.")
            url.set("https://github.com/ghosalmartin/AnySubscripts")
        }
    }
}
