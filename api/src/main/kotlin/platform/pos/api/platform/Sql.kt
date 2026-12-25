package platform.pos.api.platform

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
