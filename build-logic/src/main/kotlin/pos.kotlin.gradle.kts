// Kotlin modules: warnings are errors, one format.

plugins {
    id("pos.base")
    kotlin("jvm")
}

val libs = versionCatalogs.named("libs")

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
        // Null marks of Java libraries count as real types.
        freeCompilerArgs.add("-Xjsr305=strict")
    }
}

spotless {
    kotlin {
        target("src/**/*.kt")
        ktlint(libs.findVersion("ktlint").get().requiredVersion)
    }
}
