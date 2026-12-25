import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    id("pos.spring-service")
}

dependencies {
    implementation(platform(libs.spring.cloud.aws.bom))
    implementation(project(":pricing"))
    implementation(project(":shared"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.validation)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.spring.boot.starter.session.jdbc)
    implementation(libs.spring.boot.starter.jdbc)
    implementation(libs.spring.boot.starter.actuator)
    implementation(libs.jackson.kotlin)
    implementation(libs.kotlin.reflect)
    // Argon2 for Spring Security
    implementation(libs.bouncycastle)
    implementation(libs.spring.cloud.aws.sqs)
    implementation(libs.spring.cloud.aws.s3)
    implementation(libs.spring.cloud.aws.secrets)
    // Lets a developer's AWS profile assume a role
    runtimeOnly(libs.aws.sts)
    runtimeOnly(libs.micrometer.prometheus)
    runtimeOnly(libs.postgresql)

    testImplementation(testFixtures(project(":schema")))
    testImplementation(project(":simulator")) {
        // How it logs on its own.
        exclude(group = "org.slf4j", module = "slf4j-simple")
    }
    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.security.test)
    testImplementation(libs.testcontainers.core)
    testImplementation(libs.awaitility)
    testImplementation(libs.archunit)
}

// The contracts are the source: interfaces and data classes come from them at every build.
val contracts =
    listOf("register", "office").map { contract ->
        tasks.register<GenerateTask>("generate${contract.replaceFirstChar(Char::uppercase)}Contract") {
            generatorName = "kotlin-spring"
            inputSpec = rootProject.file("contracts/$contract.yaml")
            // The generator does not tell Gradle about the file that both contracts refer to.
            inputs.file(rootProject.file("contracts/common.yaml"))
            outputDir = layout.buildDirectory.dir("generated/contracts/$contract")
            cleanupOutput = true
            val target = "platform.pos.api.contract.$contract"
            packageName = target
            apiPackage = target
            modelPackage = target
            modelNameSuffix = "Dto"
            // What a journal entry says is read later, by the package that owns its kind.
            schemaMappings = mapOf("JournalContent" to "tools.jackson.databind.JsonNode")
            // Enums of Kotlin have a member of this name, so the generator avoids it everywhere.
            nameMappings = mapOf("entries" to "entries")
            globalProperties = mapOf("apis" to "", "models" to "")
            configOptions =
                mapOf(
                    "useSpringBoot4" to "true",
                    "interfaceOnly" to "true",
                    "skipDefaultInterface" to "true",
                    "requestMappingMode" to "none",
                    "useTags" to "true",
                    "useResponseEntity" to "false",
                    "documentationProvider" to "none",
                    "annotationLibrary" to "none",
                    "generateJsonIncludeAnnotations" to "false",
                    "generateJsonSetterNullsAnnotations" to "false",
                )
        }
    }

sourceSets.main {
    kotlin.srcDirs(contracts.map { task -> task.map { it.outputDir.dir("src/main/kotlin") } })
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
