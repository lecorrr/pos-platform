package platform.pos.schema

import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.util.UUID
import javax.sql.DataSource

/**
 * One PostgreSQL for all tests of a module, set up like the one on RDS: the owner of the tables is no superuser, and
 * the application has its own role. Tests keep out of each other's way by using their own merchant.
 */
object TestDatabase {
    const val APP_USER = "pos_app"
    const val APP_PASSWORD = "app-password-for-tests"

    private val container =
        PostgreSQLContainer("postgres:18-alpine")
            // Tests have nothing to lose in a power cut.
            .withCommand("postgres", "-c", "fsync=off", "-c", "synchronous_commit=off", "-c", "max_connections=200")
            .apply { start() }

    val jdbcUrl: String = "jdbc:postgresql://${container.host}:${container.getMappedPort(5432)}/pos"

    val owner: DataSource = createEmptyDatabase("pos")

    val app: DataSource by lazy {
        Migrator(owner).migrate(APP_PASSWORD)
        dataSource("pos", APP_USER, APP_PASSWORD)
    }

    /** Runs as the application, with the rows of one merchant in sight. */
    fun <T> asMerchant(merchantId: UUID, database: DataSource = app, work: (Connection) -> T): T =
        database.connection.use { connection ->
            connection.autoCommit = false
            connection.update("SELECT set_config('app.merchant_id', ?, true)", merchantId.toString())
            work(connection).also { connection.commit() }
        }

    fun createEmptyDatabase(name: String): DataSource {
        dataSource(container.databaseName, container.username, container.password).connection.use { superuser ->
            superuser.createStatement().use {
                it.execute(
                    """
                    DO $$ BEGIN
                        IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'pos_owner') THEN
                            CREATE ROLE pos_owner LOGIN CREATEROLE PASSWORD 'owner-password-for-tests';
                        END IF;
                    END $$
                    """.trimIndent(),
                )
                it.execute("CREATE DATABASE $name OWNER pos_owner")
            }
        }
        return dataSource(name, "pos_owner", "owner-password-for-tests")
    }

    private fun dataSource(database: String, user: String, password: String) = PGSimpleDataSource().apply {
        setURL("jdbc:postgresql://${container.host}:${container.getMappedPort(5432)}/$database")
        this.user = user
        this.password = password
    }
}

/** Runs one statement with parameters and returns the rows it changed. */
fun Connection.update(sql: String, vararg parameters: Any?): Int = prepareStatement(sql).use { statement ->
    parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
    if (statement.execute()) 0 else statement.updateCount
}

/** The first column of all rows. */
fun Connection.column(sql: String, vararg parameters: Any?): List<String> = prepareStatement(sql).use { statement ->
    parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
    statement.executeQuery().use { rows ->
        generateSequence { if (rows.next()) rows.getString(1) else null }.toList()
    }
}
