// What every module shares: the Java version, locked dependencies, JUnit, reproducible archives.

plugins {
    java
    id("com.diffplug.spotless")
    id("org.jetbrains.kotlinx.kover")
}

val libs = versionCatalogs.named("libs")

group = "platform.pos"
version = providers.gradleProperty("posVersion").getOrElse("dev")

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(libs.findVersion("java").get().requiredVersion)
    }
}

dependencyLocking {
    lockAllConfigurations()
}

dependencies {
    val bom = platform(libs.findLibrary("spring-boot-bom").get())
    implementation(bom)
    testImplementation(libs.findLibrary("junit-jupiter").get())
    testImplementation(libs.findLibrary("assertj").get())
    testRuntimeOnly(libs.findLibrary("junit-launcher").get())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
