package platform.pos.register

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import platform.pos.register.contract.CashMovedDto
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.RedemptionCancelledDto
import platform.pos.register.contract.RefundDto
import platform.pos.register.contract.SaleDto
import platform.pos.register.contract.ShiftOpenedDto
import platform.pos.register.contract.TenderDto
import platform.pos.register.contract.TenderKindDto

/** The kinds of journal entries. */
object Kinds {
    const val SALE = "SALE"
    const val REFUND = "REFUND"
    const val SHIFT_OPENED = "SHIFT_OPENED"
    const val CASH_MOVED = "CASH_MOVED"
    const val SHIFT_CLOSED = "SHIFT_CLOSED"
    const val REDEMPTION_CANCELLED = "REDEMPTION_CANCELLED"
}

internal inline fun <reified T> JsonObject.read(): T = Json.decodeFromJsonElement(this)

/** @property cashCents what should be in the drawer */
data class OpenShift(val shiftId: String, val cashier: String, val cashCents: Long)

/**
 * Where the till stands. It is computed from the journal and stored nowhere else, so the two cannot disagree.
 *
 * @property settled the card payments and the redemption that the last entry took care of
 */
data class Ledger(val shift: OpenShift? = null, val settled: Set<String> = emptySet()) {
    fun after(entry: JournalEntryDto): Ledger = when (entry.kind) {
        Kinds.SHIFT_OPENED -> entry.content.read<ShiftOpenedDto>().let {
            Ledger(OpenShift(it.shiftId, it.cashier, it.floatCents))
        }

        Kinds.SHIFT_CLOSED -> Ledger()

        Kinds.CASH_MOVED -> Ledger(shift?.plus(entry.content.read<CashMovedDto>().amountCents))

        Kinds.SALE -> entry.content.read<SaleDto>().let {
            Ledger(shift?.plus(it.tenders.cash()), it.tenders.references() + setOfNotNull(it.redemptionId))
        }

        Kinds.REFUND -> entry.content.read<RefundDto>().let {
            Ledger(shift?.plus(-it.tenders.cash()), it.tenders.references())
        }

        Kinds.REDEMPTION_CANCELLED ->
            Ledger(shift, setOf(entry.content.read<RedemptionCancelledDto>().redemptionId))

        else -> Ledger(shift)
    }

    private fun OpenShift.plus(cents: Long) = copy(cashCents = cashCents + cents)

    private fun List<TenderDto>.cash() = filter { it.kind == TenderKindDto.CASH }.sumOf { it.amountCents }

    private fun List<TenderDto>.references() = mapNotNull { it.card?.processorRef }.toSet()
}
