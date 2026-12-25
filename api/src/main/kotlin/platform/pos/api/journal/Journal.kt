package platform.pos.api.journal

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.access.RegisterPrincipal
import platform.pos.api.contract.office.DiscrepancyDto
import platform.pos.api.contract.office.DiscrepancyKindDto.QUARANTINED_ENTRY
import platform.pos.api.contract.register.JournalEntryDto
import platform.pos.api.contract.register.JournalReceiptDto
import platform.pos.api.contract.register.QuarantinedEntryDto
import platform.pos.api.discrepancies.Discrepancies
import platform.pos.api.discrepancies.Finding
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantLock
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.isTransientDatabaseFailure
import platform.pos.api.platform.one
import platform.pos.api.platform.sql
import platform.pos.api.platform.sqlForAll
import platform.pos.api.platform.storable
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.StringNode
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Takes over the journals of the tills, in order and each entry once.
 *
 * Whatever goes wrong with one entry stays with that entry: it is kept, put in quarantine and shown to a person, and
 * the ones behind it go on. Only when the database itself has a problem does the whole batch fail, and the till sends
 * it again.
 */
@Service
class Journal(
    private val db: JdbcClient,
    private val batches: NamedParameterJdbcOperations,
    private val transactions: MerchantTransactions,
    private val lock: MerchantLock,
    private val discrepancies: Discrepancies,
    private val audit: AuditLog,
    private val json: JsonMapper,
    private val meters: MeterRegistry,
    handlers: List<JournalHandler>,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val handlers = handlers.associateBy { it.kind }

    // Made at the start. Prometheus sees a counter grow, but not that one appears, and the first entry in quarantine
    // is the one that matters.
    private val quarantined = meters.counter("pos.journal.quarantined")

    fun append(caller: RegisterPrincipal, sent: List<JournalEntryDto>): JournalReceiptDto {
        val entries = sent.map { it.copy(content = storable(it.content)) }
        requireConsecutive(entries)
        val receipts = parts(entries).map { appendPart(caller, it) }
        return JournalReceiptDto(receipts.last().lastSeq, receipts.flatMap { it.quarantined })
    }

    /** One character that PostgreSQL refuses, in a name that somebody typed in, would hold up the till for ever. */
    private fun storable(node: JsonNode): JsonNode = when {
        node.isString -> StringNode.valueOf(node.stringValue().storable())

        node.isArray -> json.createArrayNode().apply { node.values().forEach { add(storable(it)) } }

        node.isObject -> json.createObjectNode().apply {
            node.properties().forEach { (name, value) -> set(name.storable(), storable(value)) }
        }

        else -> node
    }

    /**
     * Cuts a batch around every entry that keeps the other tills of the merchant waiting, so they wait for one entry
     * and not for two hundred. Each part is stored for itself. If a later one fails, the till sends the whole batch
     * again, and what is stored already is recognised.
     */
    private fun parts(entries: List<JournalEntryDto>): List<List<JournalEntryDto>> = buildList {
        var start = 0
        entries.forEachIndexed { index, entry ->
            if (!needsExclusiveLock(entry.kind)) return@forEachIndexed
            if (start < index) add(entries.subList(start, index))
            add(listOf(entry))
            start = index + 1
        }
        if (start < entries.size) add(entries.subList(start, entries.size))
    }

    private fun needsExclusiveLock(kind: String) = handlers[kind]?.needsExclusiveLock == true

    private fun appendPart(caller: RegisterPrincipal, entries: List<JournalEntryDto>): JournalReceiptDto {
        val first = entries.first().seq
        val last = entries.last().seq
        return transactions.write(caller.merchantId) {
            val till = lockTill(caller)
            val expected = till.lastSeq + 1
            if (first > expected) {
                val detail = "Entry $expected is next, not $first"
                throw ApiProblem.conflict("journal-gap", detail, mapOf("expectedSeq" to expected))
            }
            val (repeated, new) = entries.partition { it.seq < expected }
            requireSameAsStored(till, repeated)
            store(till, new.map { JournalEntry(till, it.seq, it.kind, it.occurredAt, it.content) })
            JournalReceiptDto(maxOf(till.lastSeq, last), inQuarantine(till, first, last))
        }
    }

    private fun requireConsecutive(entries: List<JournalEntryDto>) {
        val hole = entries.zipWithNext().firstOrNull { (one, next) -> next.seq != one.seq + 1 } ?: return
        throw ApiProblem.badRequest("entries: ${hole.second.seq} comes right after ${hole.first.seq}")
    }

    /** Locks the row of the till until the end, so its entries are stored one batch after the other. */
    private fun lockTill(caller: RegisterPrincipal): Till = db.sql(
        """
        SELECT merchant_id, register_id, store_id, time_zone, last_seq
        FROM registers JOIN stores USING (merchant_id, store_id)
        WHERE register_id = :register FOR NO KEY UPDATE OF registers
        """,
        "register" to caller.registerId,
    ).one()

    private class StoredEntry(val seq: Long, val contentHash: ByteArray)

    /** An entry we have already is fine if it is the same one. If not, two tills write under one name. */
    private fun requireSameAsStored(till: Till, repeated: List<JournalEntryDto>) {
        if (repeated.isEmpty()) return
        val stored = db.sql(
            """
            SELECT seq, content_hash FROM journal_entries
            WHERE register_id = :register AND seq BETWEEN :first AND :last
            """,
            "register" to till.registerId,
            "first" to repeated.first().seq,
            "last" to repeated.last().seq,
        ).all<StoredEntry>().associateBy { it.seq }

        val other = repeated.firstOrNull {
            !hash(it.kind, it.occurredAt, it.content).contentEquals(stored[it.seq]?.contentHash)
        } ?: return
        log.error("Till {} sent another entry {} than before", till.registerId, other.seq)
        val detail = "Entry ${other.seq} was something else before. Does another till use this token?"
        throw ApiProblem.conflict("journal-fork", detail)
    }

    /** The same whatever the order of the fields, since JSON promises none. */
    private fun hash(kind: String, occurredAt: OffsetDateTime, content: JsonNode): ByteArray =
        MessageDigest.getInstance("SHA-256")
            .digest("$kind\n${occurredAt.toInstant()}\n${canonical(content)}".toByteArray())

    private fun canonical(node: JsonNode): String = when {
        node.isObject -> node.propertyNames().sorted().joinToString(",", "{", "}") {
            "${json.writeValueAsString(it)}:${canonical(node[it])}"
        }

        node.isArray -> node.joinToString(",", "[", "]", transform = ::canonical)

        else -> node.toString()
    }

    private fun store(till: Till, entries: List<JournalEntry>) {
        if (entries.isEmpty()) return
        if (entries.any { needsExclusiveLock(it.kind) }) {
            lock.lockExclusive(till.merchantId)
        } else {
            lock.lockShared(till.merchantId)
        }
        insert(entries)
        for (entry in entries) {
            when (val outcome = apply(entry)) {
                Outcome.Applied -> Unit
                is Outcome.Refused -> quarantine(entry, outcome.reason)
            }
        }
        db.sql(
            "UPDATE registers SET last_seq = :seq, last_seen_at = now() WHERE register_id = :register",
            "seq" to entries.last().seq,
            "register" to till.registerId,
        ).update()
        // Any text can be a kind, and each value of a tag is a time series that costs money.
        entries.groupingBy { if (it.kind in handlers) it.kind else "unknown" }.eachCount().forEach { (kind, count) ->
            meters.counter("pos.journal.entries", "kind", kind).increment(count.toDouble())
        }
    }

    private fun insert(entries: List<JournalEntry>) {
        batches.sqlForAll(
            """
            INSERT INTO journal_entries (merchant_id, register_id, seq, kind, occurred_at, content, content_hash)
            VALUES (:merchant, :register, :seq, :kind, :occurredAt, :content::jsonb, :hash)
            """,
            entries.map {
                mapOf(
                    "merchant" to it.till.merchantId,
                    "register" to it.till.registerId,
                    "seq" to it.seq,
                    "kind" to it.kind,
                    "occurredAt" to it.occurredAt,
                    "content" to it.content.toString(),
                    "hash" to hash(it.kind, it.occurredAt, it.content),
                )
            },
        )
    }

    private sealed interface Outcome {
        data object Applied : Outcome

        /** The entry left nothing behind. The reason is for the person who will look at it. */
        data class Refused(val reason: String) : Outcome
    }

    private fun apply(entry: JournalEntry): Outcome {
        val handler =
            handlers[entry.kind] ?: return Outcome.Refused("This version of the server does not know this kind")
        return try {
            transactions.withSavepoint { handler.apply(entry) }
            Outcome.Applied
        } catch (unusable: UnusableEntry) {
            Outcome.Refused(unusable.message)
        } catch (contradiction: DataIntegrityViolationException) {
            log.warn("Entry {} contradicts what is stored", entry.id, contradiction)
            val cause = contradiction.mostSpecificCause.message?.lines()?.first()
            Outcome.Refused("It contradicts what is stored: $cause")
        } catch (failure: RuntimeException) {
            if (isTransientDatabaseFailure(failure)) throw failure
            // A mistake of ours. The till must not hang on it for ever, so the entry waits for a corrected version.
            log.error("Entry {} failed", entry.id, failure)
            Outcome.Refused("The server failed on it: ${failure.javaClass.simpleName}")
        }
    }

    private fun quarantine(entry: JournalEntry, problem: String) {
        setQuarantineReason(entry, problem)
        val finding = Finding(
            QUARANTINED_ENTRY,
            subject = entry.id.toString(),
            detail = "${entry.kind} number ${entry.seq}: $problem",
            storeId = entry.till.storeId,
            registerId = entry.till.registerId,
        )
        discrepancies.report(entry.till.merchantId, finding)
        quarantined.increment()
    }

    private fun setQuarantineReason(entry: JournalEntry, reason: String?) {
        db.sql(
            "UPDATE journal_entries SET quarantine_reason = :reason WHERE register_id = :register AND seq = :seq",
            "reason" to reason,
            "register" to entry.till.registerId,
            "seq" to entry.seq,
        ).update()
    }

    private fun inQuarantine(till: Till, first: Long, last: Long): List<QuarantinedEntryDto> = db.sql(
        """
        SELECT seq, quarantine_reason AS reason FROM journal_entries
        WHERE register_id = :register AND seq BETWEEN :first AND :last AND quarantine_reason IS NOT NULL ORDER BY seq
        """,
        "register" to till.registerId,
        "first" to first,
        "last" to last,
    ).all()

    /** Tries an entry again, after a new version of the server learned to read it. */
    fun retry(caller: OfficePrincipal, discrepancyId: UUID): DiscrepancyDto = transactions.write(caller.merchantId) {
        val found = discrepancies.find(discrepancyId)
        if (found.kind != QUARANTINED_ENTRY || found.closedAt != null) {
            throw ApiProblem.conflict("not-in-quarantine", "This is not about an entry in quarantine")
        }
        val subject = discrepancies.subjectOf(discrepancyId)
        val id = EntryId.parse(subject)
        val till = lockTill(RegisterPrincipal(caller.merchantId, id.registerId))
        lock.lockExclusive(caller.merchantId)

        val entry = load(till, id.seq)
        when (val outcome = apply(entry)) {
            Outcome.Applied -> {
                setQuarantineReason(entry, null)
                discrepancies.resolve(QUARANTINED_ENTRY, listOf(subject), "It worked when it was tried again")
            }

            is Outcome.Refused -> quarantine(entry, outcome.reason)
        }
        audit.add(caller.merchantId, caller.userId, "entry-retried", subject)
        discrepancies.find(discrepancyId)
    }

    private data class EntryRow(val kind: String, val occurredAt: OffsetDateTime, val content: String)

    private fun load(till: Till, seq: Long): JournalEntry {
        val row = db.sql(
            """
            SELECT kind, occurred_at, content::text FROM journal_entries WHERE register_id = :register AND seq = :seq
            """,
            "register" to till.registerId,
            "seq" to seq,
        ).one<EntryRow>()
        return JournalEntry(till, seq, row.kind, row.occurredAt, json.readTree(row.content))
    }
}
