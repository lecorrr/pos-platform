// For modules where a wrong result costs money: PIT changes the code in small ways, and a test has to notice each one.

plugins {
    java
    id("info.solidsoft.pitest")
}

val libs = versionCatalogs.named("libs")

pitest {
    pitestVersion = libs.findVersion("pitest").get().requiredVersion
    junit5PluginVersion = libs.findVersion("pitestJunit5").get().requiredVersion
    threads = 4
    outputFormats = setOf("XML", "HTML")
    timestampedReports = false
    mutationThreshold = 100
}
