plugins {
    id("pos.contract-client")
    `java-library`
}

dependencies {
    api(libs.kotlinx.serialization.json)
}

contract {
    name = "register"
    messagesPackage = "platform.pos.register.contract"
}
