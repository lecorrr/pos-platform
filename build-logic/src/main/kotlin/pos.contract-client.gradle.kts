// Programs that talk to the API. Their messages come from the contract, like the server's.

import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    id("pos.kotlin-serialization")
    id("pos.contract")
}

interface ContractClient {
    /** The name of the file in contracts/, without its ending. */
    val name: Property<String>
    val messagesPackage: Property<String>
}

val contract = extensions.create<ContractClient>("contract")

val messages = tasks.register<GenerateTask>("generateMessages") {
    generatorName = "kotlin"
    library = "jvm-ktor"
    inputSpec = contract.name.map { rootProject.layout.projectDirectory.file("contracts/$it.yaml") }
    // The generator does not tell Gradle about the file that the contracts refer to.
    inputs.file(rootProject.file("contracts/common.yaml"))
    outputDir = layout.buildDirectory.dir("generated/messages")
    cleanupOutput = true
    modelPackage = contract.messagesPackage
    modelNameSuffix = "Dto"
    schemaMappings = mapOf("JournalContent" to "kotlinx.serialization.json.JsonObject")
    typeMappings = mapOf("UUID" to "kotlin.String", "DateTime" to "kotlin.String", "date" to "kotlin.String")
    // Enums of Kotlin have a member of this name, so the generator avoids it everywhere.
    nameMappings = mapOf("entries" to "entries")
    globalProperties = mapOf("models" to "", "modelDocs" to "false", "modelTests" to "false")
    configOptions = mapOf("serializationLibrary" to "kotlinx_serialization", "enumPropertyNaming" to "original")
}

plugins.withId("org.jetbrains.kotlin.jvm") {
    the<SourceSetContainer>()["main"].extensions.getByName<SourceDirectorySet>("kotlin")
        .srcDir(messages.map { it.outputDir.dir("src/main/kotlin") })
}
