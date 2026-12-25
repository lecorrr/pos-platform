plugins {
    id("pos.spring-service")
}

dependencies {
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.jackson.kotlin)
    implementation(libs.kotlin.reflect)
    runtimeOnly(libs.micrometer.prometheus)
    runtimeOnly(libs.postgresql)

    testImplementation(testFixtures(project(":schema")))
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.archunit)
}

springBoot {
    buildInfo {
        // The build time would make every build of the same commit different.
        excludes = setOf("time")
    }
}

tasks.bootJar {
    archiveFileName = "api.jar"
}

tasks.jar {
    enabled = false
}
