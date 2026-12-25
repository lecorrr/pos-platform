package platform.pos.register

import platform.pos.register.contract.CardPaymentDto
import java.io.IOException

/**
 * The device that takes cards. The till tells it an amount and a reference of its own, and never sees a card number.
 * Every call throws an [IOException] when the terminal does not answer.
 */
interface CardTerminal {
    sealed interface Answer {
        data class Approved(val card: CardPaymentDto) : Answer

        data class Declined(val reason: String) : Answer
    }

    suspend fun charge(reference: String, amountCents: Long): Answer

    suspend fun payBack(reference: String, amountCents: Long): Answer

    /** Undoes whatever was done under this reference. Fine if there was nothing. */
    suspend fun cancel(reference: String)
}

/** Stands in for a terminal, and approves everything up to a limit. */
class SimulatedTerminal(private val limitCents: Long = 5_000_00) : CardTerminal {
    override suspend fun charge(reference: String, amountCents: Long): CardTerminal.Answer {
        if (amountCents > limitCents) return CardTerminal.Answer.Declined("over the limit of the card")
        return approved(reference)
    }

    override suspend fun payBack(reference: String, amountCents: Long): CardTerminal.Answer = approved(reference)

    override suspend fun cancel(reference: String) = Unit

    private fun approved(reference: String) = CardTerminal.Answer.Approved(CardPaymentDto(reference, "visa", "4242"))
}
