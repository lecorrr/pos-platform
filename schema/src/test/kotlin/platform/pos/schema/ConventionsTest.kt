package platform.pos.schema

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What nobody sees in a review, asked of the catalog of the migrated database. */
class ConventionsTest {
    @Test
    fun `every foreign key has an index, every check a name, and every type says exactly what it holds`() {
        val broken = TestDatabase.app.connection.use {
            it.column(
                """
                SELECT conrelid::regclass || '.' || conname || ': no index' FROM pg_constraint key
                WHERE contype = 'f' AND conparentid = 0 AND NOT EXISTS (
                    SELECT FROM pg_index i
                    WHERE i.indrelid = key.conrelid AND i.indpred IS NULL AND i.indkey[0] = ANY (key.conkey))
                UNION ALL
                SELECT conrelid::regclass || '.' || conname || ': no name of its own' FROM pg_constraint
                WHERE contype = 'c' AND connamespace = 'public'::regnamespace AND conname ~ '_check\d*$'
                UNION ALL
                SELECT attrelid::regclass || '.' || attname || ': ' || format_type(atttypid, atttypmod)
                FROM pg_attribute JOIN pg_class ON pg_class.oid = attrelid
                WHERE relkind = 'r' AND relnamespace = 'public'::regnamespace AND attnum > 0 AND NOT attisdropped
                  AND (atttypid IN ('timestamp'::regtype, 'bpchar'::regtype, 'money'::regtype, 'real'::regtype)
                       OR atttypid = 'numeric'::regtype AND atttypmod = -1)
                """.trimIndent(),
            )
        }

        assertThat(broken).containsExactlyInAnyOrderElementsOf(NOT_OURS)
    }

    private companion object {
        /** Flyway and Spring Session bring their tables as they are. */
        val NOT_OURS = listOf(
            "flyway_schema_history.installed_on: timestamp without time zone",
            "spring_session.primary_id: character(36)",
            "spring_session.session_id: character(36)",
            "spring_session_attributes.session_primary_id: character(36)",
        )
    }
}
