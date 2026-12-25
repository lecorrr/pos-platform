plugins {
    id("pos.contract-client")
    `java-library`
}

dependencies {
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)

    testImplementation(libs.kotlinx.coroutines.test)
}

contract {
    name = "register"
    messagesPackage = "platform.pos.register.contract"
}
