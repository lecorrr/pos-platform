plugins {
    id("pos.contract-client")
    `java-library`
    application
}

dependencies {
    api(project(":register"))
    implementation(libs.ktor.client.java)
    implementation(libs.clikt)
    runtimeOnly(libs.slf4j.simple)
}

contract {
    name = "office"
    messagesPackage = "platform.pos.simulator.contract"
}

application {
    applicationName = "pos-simulator"
    mainClass = "platform.pos.simulator.MainKt"
}
