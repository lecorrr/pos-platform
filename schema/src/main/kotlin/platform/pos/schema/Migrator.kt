package platform.pos.schema

import org.flywaydb.core.Flyway
import java.sql.Connection
import javax.sql.DataSource

/**
 * Brings a database to the schema of this version. It runs as the owner of the tables. The application signs in as
 * `pos_app`, which can neither change tables nor get around row-level security.
 */
class Migrator(private val owner: DataSource) {
    /** Returns the version the schema has now. Safe to run again, and by two deployments at once. */
    fun migrate(appPassword: String): String {
        owner.connection.use { it.createOrUpdateAppRole(appPassword) }
        val flyway =
            Flyway
                .configure()
                .dataSource(owner)
                // A blocked migration gives up, instead of queueing every request of the running version behind it.
                .initSql("SET lock_timeout = '5s'")
                .load()
        flyway.migrate()
        return flyway
            .info()
            .current()
            .version.version
    }

    private fun Connection.createOrUpdateAppRole(password: String) {
        autoCommit = false
        createStatement().use { statement ->
            // Until the commit. PostgreSQL refuses to change a role that somebody else is just changing.
            statement.execute("SELECT pg_advisory_xact_lock($ROLE_LOCK)")
            val exists = statement.executeQuery("SELECT 1 FROM pg_roles WHERE rolname = 'pos_app'").next()
            if (!exists) statement.execute("CREATE ROLE pos_app LOGIN")
        }
        // Role commands take no parameters, so PostgreSQL itself quotes the password.
        val command =
            prepareStatement("SELECT format('ALTER ROLE pos_app PASSWORD %L', ?)").use { query ->
                query.setString(1, password)
                query.executeQuery().run {
                    next()
                    getString(1)
                }
            }
        createStatement().use { it.execute(command) }
        commit()
    }

    private companion object {
        /** Any number, as long as nothing else locks it in this database. */
        const val ROLE_LOCK = 180_801
    }
}
