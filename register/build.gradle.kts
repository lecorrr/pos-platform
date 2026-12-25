plugins {
    id("pos.contract-client")
    `java-library`
    application
}

dependencies {
    // Till and server compute with the same code, so they cannot disagree about a cent.
    api(project(":pricing"))
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    implementation(libs.ktor.client.java)
    implementation(libs.clikt)
    runtimeOnly(libs.slf4j.simple)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.ktor.client.mock)
}

contract {
    name = "register"
    messagesPackage = "platform.pos.register.contract"
}

application {
    applicationName = "pos-till"
    mainClass = "platform.pos.register.cli.MainKt"
}

tasks.test {
    // Tests run with assertions, and then coroutines switch to a debug mode in which cancelling looks different to the
    // HTTP client. A till never runs in it.
    systemProperty("kotlinx.coroutines.debug", "off")
}
