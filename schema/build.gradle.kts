plugins {
    id("pos.kotlin")
    `java-library`
    `java-test-fixtures`
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.flyway.core)
    runtimeOnly(libs.flyway.postgresql)
    implementation(libs.postgresql)

    testFixturesImplementation(platform(libs.spring.boot.bom))
    testFixturesImplementation(libs.testcontainers.postgresql)
    testFixturesImplementation(libs.postgresql)
}
