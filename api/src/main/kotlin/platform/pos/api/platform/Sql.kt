package platform.pos.api.platform

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec

/*
 * Reading rows in Kotlin's terms: a row that has to be there, one that may be missing, or all of them. The columns fill
 * the constructor of a data class by name, price_cents becoming priceCents.
 */

/** Runs a statement with its parameters by name. */
fun JdbcClient.sql(sql: String, vararg parameters: Pair<String, Any?>): StatementSpec =
    parameters.fold(sql(sql.trimIndent())) { statement, (name, value) -> statement.param(name, value) }

inline fun <reified T : Any> StatementSpec.all(): List<T> = query(T::class.java).list().requireNoNulls()

inline fun <reified T : Any> StatementSpec.one(): T = checkNotNull(query(T::class.java).single())

inline fun <reified T : Any> StatementSpec.oneOrNull(): T? = query(T::class.java).optional().orElse(null)

/** Runs a statement once for every row of parameters, in one round trip. */
fun NamedParameterJdbcOperations.sqlForAll(sql: String, rows: List<Map<String, Any?>>) {
    if (rows.isNotEmpty()) batchUpdate(sql.trimIndent(), rows.map(::MapSqlParameterSource).toTypedArray())
}

/** PostgreSQL has no place for the character NUL in a text, and refuses the whole statement for it. */
fun String.storable(): String = replace('\u0000', '\uFFFD')
