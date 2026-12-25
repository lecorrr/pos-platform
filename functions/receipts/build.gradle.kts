plugins {
    id("pos.lambda")
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.aws.lambda.events)
    implementation(libs.aws.s3)
    implementation(libs.kotlinx.html)
}
