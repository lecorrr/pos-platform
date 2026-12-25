plugins {
    id("pos.contract-client")
    `java-library`
}

dependencies {
    // Till and server compute with the same code, so they cannot disagree about a cent.
    api(project(":pricing"))
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlinx.coroutines.test)
}

contract {
    name = "register"
    messagesPackage = "platform.pos.register.contract"
}
