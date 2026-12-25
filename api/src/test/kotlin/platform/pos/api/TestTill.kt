package platform.pos.api

import java.time.Instant
import java.util.UUID

/** An entry of a journal, before it is sent. */
class Entry(val seq: Long, val kind: String, val occurredAt: Instant, val content: Map<String, Any?>) {
    fun with(vararg changes: Pair<String, Any?>) = Entry(seq, kind, occurredAt, content + changes)

    fun json() = mapOf("seq" to seq, "kind" to kind, "occurredAt" to occurredAt.toString(), "content" to content)
}

/** Writes a journal as a till does, and hands over whatever a test tells it to. */
class TestTill(val api: TestHttp.Till, val registerId: String) {
    val shiftId = "${UUID.randomUUID()}"
    private var lastSeq = 0L

    fun entry(kind: String, content: Map<String, Any?>) = Entry(++lastSeq, kind, Instant.now(), content)

    fun openShift(floatCents: Long = 10_000) =
        entry("SHIFT_OPENED", mapOf("shiftId" to shiftId, "cashier" to "Ana", "floatCents" to floatCents))

    fun moveCash(amountCents: Long) = entry(
        "CASH_MOVED",
        mapOf("shiftId" to shiftId, "cashier" to "Ana", "amountCents" to amountCents, "reason" to "Bank"),
    )

    fun closeShift(countedCents: Long) =
        entry("SHIFT_CLOSED", mapOf("shiftId" to shiftId, "cashier" to "Ana", "countedCents" to countedCents))

    fun send(vararg entries: Entry): TestHttp.Answer = send(entries.toList())

    fun send(entries: List<Entry>): TestHttp.Answer =
        api.post("/journal", mapOf("entries" to entries.map { it.json() }))

    /** For entries that have to be fine. */
    fun hand(vararg entries: Entry): TestTill = apply {
        val answer = send(*entries)
        check(answer.status == 200 && answer["quarantined"].isEmpty) { "The server did not like it: ${answer.body}" }
    }
}
