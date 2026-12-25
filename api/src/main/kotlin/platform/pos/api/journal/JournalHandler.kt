package platform.pos.api.journal

import tools.jackson.databind.JsonNode
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

/**
 * The till an entry comes from.
 *
 * @param lastSeq the last entry that was stored before the running transaction
 */
data class Till(val merchantId: UUID, val registerId: UUID, val storeId: UUID, val timeZone: String, val lastSeq: Long)

/** An entry as the till wrote it. Nobody has looked into the content yet. */
class JournalEntry(
    val till: Till,
    val seq: Long,
    val kind: String,
    val occurredAt: OffsetDateTime,
    val content: JsonNode,
) {
    /** The day in the time zone of the store. A sale at 11 pm in New York is not a sale of the next day. */
    val businessDate: LocalDate get() = occurredAt.atZoneSameInstant(ZoneId.of(till.timeZone)).toLocalDate()

    val id: EntryId get() = EntryId(till.registerId, seq)
}

/** How a discrepancy names an entry. */
data class EntryId(val registerId: UUID, val seq: Long) {
    override fun toString() = "$registerId/$seq"

    companion object {
        fun parse(text: String): EntryId {
            val (registerId, seq) = text.split('/')
            return EntryId(UUID.fromString(registerId), seq.toLong())
        }
    }
}

/** Knows what to do with one kind of entry. The journal finds all handlers by itself. */
interface JournalHandler {
    val kind: String

    /** Whether it is compared with what other tills or the card processor reported. See MerchantLock. */
    val needsExclusiveLock: Boolean get() = false

    /** Throws [UnusableEntry] if the entry makes no sense. Whatever was written by then is undone. */
    fun apply(entry: JournalEntry)
}

/** The entry cannot be used, now or later. The message is for the person who will look at it. */
class UnusableEntry(override val message: String) : RuntimeException(message)
