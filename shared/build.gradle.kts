plugins {
    id("pos.kotlin-serialization")
    `java-library`
}

dependencies {
    api(libs.kotlinx.serialization.json)
}
