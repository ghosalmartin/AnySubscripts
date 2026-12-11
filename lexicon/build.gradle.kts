plugins {
    kotlin("jvm")
    `maven-publish`
}

group = rootProject.group
version = rootProject.version

repositories {
    mavenCentral()
    maven("https://jitpack.io")
}

dependencies {
    api(project(":"))
    api("com.github.ghosalmartin:Lexicon:9a2bd1e2ea")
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

java {
    withSourcesJar()
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "anysubscripts-lexicon"
            from(components["java"])
            pom {
                name.set("AnySubscripts Lexicon")
                description.set("Address AnySubscripts stores and ponds with Lexicon tags.")
                url.set("https://github.com/ghosalmartin/AnySubscripts")
            }
        }
    }
}
