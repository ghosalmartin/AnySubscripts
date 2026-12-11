rootProject.name = "anysubscripts"

include(":lexicon")
project(":lexicon").name = "anysubscripts-lexicon"

// JitPack only has JVM builds of the Lexicon runtime, so build it from a checkout beside this one when there is one.
if (file("../Lexicon/Kotlin").isDirectory) {
    includeBuild("../Lexicon/Kotlin") {
        dependencySubstitution {
            substitute(module("com.github.ghosalmartin.Lexicon:kotlin-lexicon")).using(project(":"))
        }
    }
}
