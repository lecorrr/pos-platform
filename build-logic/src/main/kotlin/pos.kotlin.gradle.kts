// Kotlin modules: warnings are errors, one format.

plugins {
    id("pos.base")
    kotlin("jvm")
}

val libs = versionCatalogs.named("libs")

kotlin {
    compilerOptions {
        allWarningsAsErrors = true
        // Null marks of Java libraries count as real types; annotations on a constructor property mean the parameter too.
        freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
    }
}

spotless {
    kotlin {
        target("src/**/*.kt")
        ktlint(libs.findVersion("ktlint").get().requiredVersion)
    }
}
