package platform.pos.api

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.library.Architectures.layeredArchitecture
import com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices
import org.junit.jupiter.api.Test

/** The table "Modules" in ARCHITECTURE.md, as a test. */
class ArchitectureTest {
    private val api = "platform.pos.api"
    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.DoNotIncludeTests())
        .importPackages(api)

    @Test
    fun `packages use only what they may`() {
        val mayUse = mapOf(
            "access" to emptyList(),
            "stores" to listOf("access"),
            "discrepancies" to listOf("access"),
            "catalog" to listOf("access"),
            "journal" to listOf("access", "discrepancies"),
            "sales" to listOf("access", "discrepancies", "catalog", "journal"),
            "shifts" to listOf("access", "discrepancies", "journal", "sales"),
            "loyalty" to listOf("access", "discrepancies", "journal", "sales"),
            "settlements" to listOf("access", "discrepancies", "journal", "sales"),
            "receipts" to listOf("journal", "sales"),
            "reports" to listOf("access"),
        )
        val layers = mayUse.keys.fold(layeredArchitecture().consideringOnlyDependenciesInLayers()) { layers, name ->
            layers.layer(name).definedBy("$api.$name..")
        }
        val rule = mayUse.keys.fold(layers) { rule, name ->
            val users = mayUse.filterValues { name in it }.keys
            if (users.isEmpty()) {
                rule.whereLayer(name).mayNotBeAccessedByAnyLayer()
            } else {
                rule.whereLayer(name).mayOnlyBeAccessedByLayers(*users.toTypedArray())
            }
        }

        rule.check(classes)
        slices().matching("$api.(*)..").should().beFreeOfCycles().check(classes)
    }

    @Test
    fun `the platform knows nothing about the shop`() {
        noClasses().that().resideInAPackage("$api.platform..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "$api.access..",
                "$api.contract..",
                "$api.sales..",
                "$api.journal..",
                "$api.catalog..",
                "$api.stores..",
            )
            .check(classes)
    }

    @Test
    fun `time comes from the clock`() {
        noClasses().should().callMethod(java.time.Instant::class.java, "now")
            .orShould().callMethod(java.time.OffsetDateTime::class.java, "now")
            .orShould().callMethod(java.time.LocalDate::class.java, "now")
            .orShould().callMethod(System::class.java, "currentTimeMillis")
            .check(classes)
    }
}
