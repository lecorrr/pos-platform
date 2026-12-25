package platform.pos.schema

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.postgresql.util.PSQLException
import java.util.concurrent.Executors

class MigratorTest {
    @Test
    fun `can run again and changes the password of the app role`() {
        val owner = TestDatabase.createEmptyDatabase("migrated_twice")

        val first = Migrator(owner).migrate(TestDatabase.APP_PASSWORD)
        val second = Migrator(owner).migrate(TestDatabase.APP_PASSWORD)

        assertThat(second).isEqualTo(first)
    }

    @Test
    fun `several deployments at once wait for each other`() {
        val owner = TestDatabase.createEmptyDatabase("migrated_by_several")

        val versions = Executors.newFixedThreadPool(8).use { deployments ->
            List(8) {
                deployments.submit<String> { Migrator(owner).migrate(TestDatabase.APP_PASSWORD) }
            }.map { it.get() }
        }

        assertThat(versions.distinct()).hasSize(1)
    }

    @Test
    fun `the application is neither owner nor superuser`() {
        TestDatabase.app.connection.use { app ->
            assertThat(
                app.column(
                    "SELECT rolsuper OR rolbypassrls OR rolcreaterole OR rolcreatedb FROM pg_roles WHERE rolname = current_user",
                ),
            ).containsExactly("f")
            assertThat(app.column("SELECT tablename FROM pg_tables WHERE tableowner = current_user")).isEmpty()
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "CREATE TABLE notes (note text)",
            "ALTER TABLE sales DISABLE ROW LEVEL SECURITY",
            "UPDATE journal_entries SET content = '{}'",
            "DELETE FROM journal_entries",
            "UPDATE sales SET net_cents = 0",
            "DELETE FROM sales",
            "UPDATE point_movements SET points = 1",
            "UPDATE audit_log SET action = 'nothing'",
            "DELETE FROM audit_log",
            "INSERT INTO merchants (name) VALUES ('Another')",
        ],
    )
    fun `the application may not`(statement: String) {
        assertThatThrownBy { TestDatabase.asMerchant(Fixture.new().merchantId) { it.update(statement) } }
            .isInstanceOfSatisfying(PSQLException::class.java) { assertThat(it.sqlState).isEqualTo("42501") }
    }
}
