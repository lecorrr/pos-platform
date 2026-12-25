package platform.pos.api.shifts

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.contract.register.CashMovedDto
import platform.pos.api.contract.register.ShiftClosedDto
import platform.pos.api.contract.register.ShiftOpenedDto
import platform.pos.api.journal.EntryReader
import platform.pos.api.journal.JournalEntry
import platform.pos.api.journal.JournalHandler
import platform.pos.api.journal.UnusableEntry
import platform.pos.api.platform.sql

@Component
class ShiftOpenedHandler(private val reader: EntryReader, private val db: JdbcClient) : JournalHandler {
    override val kind = "SHIFT_OPENED"

    override fun apply(entry: JournalEntry) {
        val opened = reader.read<ShiftOpenedDto>(entry)
        db.sql(
            """
            INSERT INTO shifts (merchant_id, shift_id, register_id, store_id, opened_at, opened_by, float_cents)
            VALUES (:merchant, :shift, :register, :store, :openedAt, :openedBy, :float)
            """,
            "merchant" to entry.till.merchantId,
            "shift" to opened.shiftId,
            "register" to entry.till.registerId,
            "store" to entry.till.storeId,
            "openedAt" to entry.occurredAt,
            "openedBy" to opened.cashier,
            "float" to opened.floatCents,
        ).update()
    }
}

@Component
class CashMovedHandler(private val reader: EntryReader, private val db: JdbcClient, private val drawers: Drawers) :
    JournalHandler {
    override val kind = "CASH_MOVED"

    override fun apply(entry: JournalEntry) {
        val moved = reader.read<CashMovedDto>(entry)
        db.sql(
            """
            INSERT INTO cash_movements
                (merchant_id, register_id, seq, shift_id, cashier, amount_cents, reason, occurred_at)
            VALUES (:merchant, :register, :seq, :shift, :cashier, :amount, :reason, :occurredAt)
            """,
            "merchant" to entry.till.merchantId,
            "register" to entry.till.registerId,
            "seq" to entry.seq,
            "shift" to moved.shiftId,
            "cashier" to moved.cashier,
            "amount" to moved.amountCents,
            "reason" to moved.reason,
            "occurredAt" to entry.occurredAt,
        ).update()
        drawers.checkAgain(entry.till, moved.shiftId)
    }
}

@Component
class ShiftClosedHandler(private val reader: EntryReader, private val drawers: Drawers) : JournalHandler {
    override val kind = "SHIFT_CLOSED"

    override fun apply(entry: JournalEntry) {
        val closed = reader.read<ShiftClosedDto>(entry)
        val found = drawers.close(entry.till, closed.shiftId, entry.occurredAt, closed.countedCents)
        if (!found) throw UnusableEntry("This till has no open shift ${closed.shiftId}")
    }
}
