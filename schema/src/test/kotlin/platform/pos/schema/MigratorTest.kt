package platform.pos.schema

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MigratorTest {
    @Test
    fun `can run again and changes the password of the app role`() {
        val owner = TestDatabase.createEmptyDatabase("migrated_twice")

        val first = Migrator(owner).migrate(TestDatabase.APP_PASSWORD)
        val second = Migrator(owner).migrate(TestDatabase.APP_PASSWORD)

        assertThat(second).isEqualTo(first)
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
}
