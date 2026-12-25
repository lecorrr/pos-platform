package platform.pos.api.platform

import java.time.DateTimeException
import java.util.Base64

/**
 * Where the next page starts: the sort key of the last row, packed into text that clients pass back without looking
 * inside. Paging by key stays fast on page 1000 and skips nothing when rows are added meanwhile.
 */
object PageCursor {
    private const val SEPARATOR = '\n'

    fun of(vararg key: Any): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(key.joinToString("$SEPARATOR").toByteArray())

    /**
     * @param parts how many of them [of] was called with for this list
     * @param read makes a key of their texts, and fails if they are none
     */
    fun <K : Any> parse(cursor: String, parts: Int, read: (List<String>) -> K): K {
        val key =
            try {
                read(split(String(Base64.getUrlDecoder().decode(cursor)), parts))
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: DateTimeException) {
                null
            }
        return key ?: throw ApiProblem.badRequest("after: not the 'next' of a page of this list")
    }

    /** Only the first part can have a line break in it: a name that somebody typed. */
    private fun split(key: String, parts: Int): List<String> {
        val pieces = key.split(SEPARATOR)
        require(pieces.size >= parts)
        return listOf(pieces.dropLast(parts - 1).joinToString("$SEPARATOR")) + pieces.takeLast(parts - 1)
    }
}

/** A page of at most [limit] rows, read with one row more to know whether there is another page. */
class Page<T>(rows: List<T>, limit: Int, keyOf: (T) -> String) {
    val items: List<T> = rows.take(limit)
    val next: String? = if (rows.size > limit) keyOf(items.last()) else null
}
