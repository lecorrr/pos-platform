// For the root of the build: which lines the tests have run, of all modules in Kotlin together. One number for all of
// them, because the tests of the API also run much of the till and of the simulator. pricing, which is Java, is not
// counted. It has a stricter rule: its tests have to notice planted mistakes.

plugins {
    base
    id("org.jetbrains.kotlinx.kover")
}

dependencies {
    subprojects.filter { it.buildFile.exists() }.forEach { kover(project(it.path)) }
}

kover {
    reports {
        filters {
            excludes {
                // What the contracts generate.
                packages("platform.pos.*.contract", "platform.pos.*.contract.*")
            }
        }
        verify {
            rule("Lines that a test runs") { minBound(90) }
        }
    }
}
