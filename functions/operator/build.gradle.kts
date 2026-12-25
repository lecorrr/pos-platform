plugins {
    id("pos.lambda")
}

dependencies {
    implementation(project(":schema"))
    implementation(libs.aws.secretsmanager)
    implementation(libs.postgresql)

    testImplementation(testFixtures(project(":schema")))
}
