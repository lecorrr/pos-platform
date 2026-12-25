package platform.pos.api

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Test

/** Rules that a compiler does not know. */
class ArchitectureTest {
    private val api = "platform.pos.api"
    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.DoNotIncludeTests())
        .importPackages(api)

    @Test
    fun `time comes from the clock`() {
        noClasses().should().callMethod(java.time.Instant::class.java, "now")
            .orShould().callMethod(java.time.OffsetDateTime::class.java, "now")
            .orShould().callMethod(java.time.LocalDate::class.java, "now")
            .orShould().callMethod(System::class.java, "currentTimeMillis")
            .check(classes)
    }
}
