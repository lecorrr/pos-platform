package platform.pos.api.platform

import java.util.Base64

/**
 * Where the next page starts: the sort key of the last row, packed into text that clients pass back without looking
 * inside. Paging by key stays fast on page 1000 and skips nothing when rows are added meanwhile.
 */
object PageCursor {
    private const val SEPARATOR = '\n'

    fun of(vararg key: Any): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(key.joinToString("$SEPARATOR").toByteArray())

    fun parse(cursor: String, parts: Int): List<String> {
        val key =
            try {
                String(Base64.getUrlDecoder().decode(cursor)).split(SEPARATOR)
            } catch (_: IllegalArgumentException) {
                emptyList()
            }
        if (key.size != parts) throw ApiProblem.badRequest("after: not the 'next' of a page of this list")
        return key
    }
}

/** A page of at most [limit] rows, read with one row more to know whether there is another page. */
class Page<T>(rows: List<T>, limit: Int, keyOf: (T) -> String) {
    val items: List<T> = rows.take(limit)
    val next: String? = if (rows.size > limit) keyOf(items.last()) else null
}
