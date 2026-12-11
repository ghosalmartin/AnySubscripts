plugins {
    kotlin("jvm") version "2.0.20"
    `maven-publish`
}

group = "io.github.ghosalmartin"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(kotlin("test"))
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}

tasks.test {
    useJUnitPlatform()
}

kotlin {
    jvmToolchain(17)
    explicitApi()
}

tasks.compileTestKotlin {
    compilerOptions.optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
}

java {
    withSourcesJar()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "anysubscripts"
            from(components["java"])
            pom {
                name.set("AnySubscripts")
                description.set("Routed streams, batch updates and atomic transactions over Any? trees, for Kotlin coroutines.")
                url.set("https://github.com/ghosalmartin/AnySubscripts")
            }
        }
    }
}
