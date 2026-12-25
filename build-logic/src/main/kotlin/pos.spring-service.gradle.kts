// A Spring Boot application in Kotlin whose interfaces are generated from contracts.

plugins {
    id("pos.kotlin")
    // Spring has to subclass some beans, and Kotlin classes are final by default.
    kotlin("plugin.spring")
    id("org.springframework.boot")
    id("pos.contract")
}
