plugins {
    id("pos.java")
    id("pos.mutation-tested")
    `java-library`
}

dependencies {
    testImplementation(libs.jqwik)
}

pitest {
    targetClasses = setOf("platform.pos.pricing.*")
}
