package platform.pos.schema

import java.sql.Connection
import javax.sql.DataSource

/**
 * Makes a database fit for use that came from a backup. Tills and people know things that it has forgotten. The runbook
 * says when to run this, and what is left for a person to do.
 */
class AfterRestore(private val owner: DataSource) {
    data class Done(val merchants: Int, val sessionsEnded: Int)

    fun run(): Done = owner.connection.use { connection ->
        connection.autoCommit = false
        // The owner obeys row-level security as well. This lifts it for all merchants, until the transaction ends.
        connection.update("ALTER TABLE merchants NO FORCE ROW LEVEL SECURITY")
        val merchants = connection.update(
            """
            UPDATE merchants SET price_book_version = price_book_version + $MAX_LOST_VERSIONS,
                                 price_book_complete_before = price_book_version + $MAX_LOST_VERSIONS
            """,
        )
        connection.update("ALTER TABLE merchants FORCE ROW LEVEL SECURITY")
        // Somebody may have signed out, or been thrown out, after the backup.
        val sessions = connection.update("DELETE FROM spring_session")
        connection.commit()
        Done(merchants, sessions)
    }

    private fun Connection.update(sql: String): Int = createStatement().use { it.executeUpdate(sql.trimIndent()) }

    private companion object {
        /** More price changes than there can be since the last backup. No version may be used for two price books. */
        const val MAX_LOST_VERSIONS = 1000
    }
}
