plugins {
    id("pos.lambda")
}

dependencies {
    implementation(project(":schema"))
    implementation(libs.aws.secretsmanager)
    implementation(libs.postgresql)

    testImplementation(testFixtures(project(":schema")))
}

tasks.named<Zip>("lambdaZip") {
    // The certificates of RDS, to be sure that the other end is the database.
    from(rootProject.file("schema/rds-ca.pem"))
}
