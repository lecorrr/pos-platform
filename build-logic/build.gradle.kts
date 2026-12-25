plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.plugin.kotlin)
    implementation(libs.plugin.kotlin.spring)
    implementation(libs.plugin.kotlin.serialization)
    implementation(libs.plugin.spring.boot)
    implementation(libs.plugin.openapi.generator)
    implementation(libs.plugin.spotless)
    implementation(libs.plugin.errorprone)
    implementation(libs.plugin.nullaway)
    implementation(libs.plugin.pitest)
    implementation(libs.plugin.kover)
}
