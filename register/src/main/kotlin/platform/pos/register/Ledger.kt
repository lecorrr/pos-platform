package platform.pos.register

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import platform.pos.register.contract.CashMovedDto
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.ShiftOpenedDto

/** The kinds of journal entries. */
object Kinds {
    const val SHIFT_OPENED = "SHIFT_OPENED"
    const val CASH_MOVED = "CASH_MOVED"
    const val SHIFT_CLOSED = "SHIFT_CLOSED"
}

internal inline fun <reified T> JsonObject.read(): T = Json.decodeFromJsonElement(this)

/** @property cashCents what should be in the drawer */
data class OpenShift(val shiftId: String, val cashier: String, val cashCents: Long)

/** Where the till stands. It is computed from the journal and stored nowhere else, so the two cannot disagree. */
data class Ledger(val shift: OpenShift? = null) {
    fun after(entry: JournalEntryDto): Ledger = when (entry.kind) {
        Kinds.SHIFT_OPENED -> entry.content.read<ShiftOpenedDto>().let {
            Ledger(OpenShift(it.shiftId, it.cashier, it.floatCents))
        }

        Kinds.SHIFT_CLOSED -> Ledger()

        Kinds.CASH_MOVED -> Ledger(shift?.plus(entry.content.read<CashMovedDto>().amountCents))

        else -> Ledger(shift)
    }

    private fun OpenShift.plus(cents: Long) = copy(cashCents = cashCents + cents)
}
