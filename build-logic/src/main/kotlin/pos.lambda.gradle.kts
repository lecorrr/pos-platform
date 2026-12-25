// A Lambda function in Kotlin. The zip holds the jars in lib/, which the Java runtime loads faster than one large jar.

plugins {
    id("pos.kotlin-serialization")
}

val libs = versionCatalogs.named("libs")

dependencies {
    // The version of the AWS SDK that the API uses too.
    implementation(platform(libs.findLibrary("spring-cloud-aws-bom").get()))
    implementation(libs.findLibrary("kotlinx-serialization-json").get())
    implementation(libs.findLibrary("aws-lambda-core").get())
    implementation(libs.findLibrary("aws-url-connection-client").get())
    runtimeOnly(libs.findLibrary("slf4j-simple").get())
}

configurations.runtimeClasspath {
    // The small client that comes with the JDK is enough, and starts faster than these.
    exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
    exclude(group = "software.amazon.awssdk", module = "apache-client")
    exclude(group = "software.amazon.awssdk", module = "apache5-client")
}

val lambdaZip = tasks.register<Zip>("lambdaZip") {
    description = "Packs the function as Lambda wants it."
    group = LifecycleBasePlugin.BUILD_GROUP
    archiveFileName = "${project.name}.zip"
    destinationDirectory = layout.buildDirectory.dir("lambda")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    into("lib") {
        from(tasks.named("jar"), configurations.named("runtimeClasspath"))
    }
}

tasks.assemble {
    dependsOn(lambdaZip)
}
