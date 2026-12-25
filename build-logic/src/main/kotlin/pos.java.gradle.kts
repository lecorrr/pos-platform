// Java modules: bug patterns and null rules are compile errors, warnings too.

import net.ltgt.gradle.errorprone.errorprone
import net.ltgt.gradle.nullaway.nullaway

plugins {
    id("pos.base")
    id("net.ltgt.errorprone")
    id("net.ltgt.nullaway")
}

val libs = versionCatalogs.named("libs")

dependencies {
    errorprone(libs.findLibrary("errorprone-core").get())
    errorprone(libs.findLibrary("nullaway").get())
    compileOnly(libs.findLibrary("jspecify").get())
}

nullaway {
    onlyNullMarked = true
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-processing", "-Werror", "-parameters"))
    options.errorprone.nullaway { error() }
}

spotless {
    java {
        palantirJavaFormat(libs.findVersion("palantirJavaFormat").get().requiredVersion)
    }
}
