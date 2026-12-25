plugins {
    `kotlin-dsl`
}

dependencies {
    implementation(libs.plugin.kotlin)
    implementation(libs.plugin.spotless)
    implementation(libs.plugin.errorprone)
    implementation(libs.plugin.nullaway)
    implementation(libs.plugin.pitest)
    implementation(libs.plugin.kover)
}
