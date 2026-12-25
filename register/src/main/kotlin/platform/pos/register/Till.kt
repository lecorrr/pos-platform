package platform.pos.register

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import platform.pos.pricing.CashRounding
import platform.pos.pricing.PricedCart
import platform.pos.pricing.Pricing
import platform.pos.pricing.RefundShare
import platform.pos.register.contract.CashMovedDto
import platform.pos.register.contract.MemberDto
import platform.pos.register.contract.RedemptionCancelledDto
import platform.pos.register.contract.RefundDto
import platform.pos.register.contract.RefundLineDto
import platform.pos.register.contract.RegisterStateDto
import platform.pos.register.contract.SaleDto
import platform.pos.register.contract.SaleLineDto
import platform.pos.register.contract.ShiftClosedDto
import platform.pos.register.contract.ShiftOpenedDto
import platform.pos.register.contract.SoldLineDto
import platform.pos.register.contract.SoldSaleDto
import platform.pos.register.contract.TenderDto
import platform.pos.register.contract.TenderKindDto
import java.io.IOException
import java.nio.file.Path
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.math.absoluteValue
import kotlin.math.min

/** The cashier has to do something else. The message says what is wrong. */
class NotPossible(message: String) : RuntimeException(message)

/** How the customer pays. */
sealed interface PayWith {
    /** @property givenCents null for the exact amount */
    data class Cash(val givenCents: Long? = null) : PayWith

    data object Card : PayWith
}

/** @property spendPoints how many of the points to use for this sale; a point is a cent */
data class Loyalty(val memberId: String, val spendPoints: Long = 0)

/**
 * What a cashier does. It all works without a network, except spending points and refunding the sale of another till.
 *
 * Use [open].
 */
class Till private constructor(
    directory: TillDirectory,
    private val server: PosServer,
    private val terminal: CardTerminal,
    clock: Clock,
    private val disk: CoroutineDispatcher,
) : AutoCloseable {
    /**
     * What was started outside the till for a sale that is not in the journal yet. It is on the disk before it starts,
     * so it can be undone after a crash.
     *
     * @property cards references of card payments
     */
    @Serializable
    private data class Unfinished(
        val cards: Set<String> = emptySet(),
        val redemptions: Set<RedemptionCancelledDto> = emptySet(),
    )

    private val shop =
        Stored(directory.shop, RegisterStateDto.serializer()) { throw NotPossible("Enrol this till first") }
    private val pricesOnDisk = Stored(directory.prices, Prices.serializer()) { Prices() }
    private val unfinished = Stored(directory.unfinished, Unfinished.serializer()) { Unfinished() }

    @Volatile
    private var ledger = Ledger()
    private val journal = JournalFile(directory.journal, clock) { ledger = ledger.after(it) }
    private val printer = ReceiptPrinter()
    private val random = SecureRandom()
    private val oneAtATime = Mutex()

    val sync = Sync(journal, shop, pricesOnDisk, server, clock, disk)
    val settings: RegisterStateDto get() = shop.value
    val prices: Prices get() = pricesOnDisk.value
    val shift: OpenShift? get() = ledger.shift

    fun newCart() = Cart(prices)

    override fun close() = journal.close()

    /**
     * Everything that changes something goes through here. Points and card payments of a sale that did not work out are
     * given back, now or, if the till dies, at the next start.
     */
    private suspend fun <T> change(action: suspend () -> T): T = oneAtATime.withLock {
        withContext(disk) {
            undoUnfinished()
            try {
                action()
            } finally {
                withContext(NonCancellable) { undoUnfinished() }
            }
        }
    }

    private suspend fun undoUnfinished() {
        val settled = ledger.settled
        for (redemption in unfinished.value.redemptions) {
            if (redemption.redemptionId !in settled) write(Kinds.REDEMPTION_CANCELLED, redemption)
        }
        // A terminal that does not answer is asked again next time.
        val cards = unfinished.value.cards.filterTo(mutableSetOf()) { it !in settled && !isCancelled(it) }
        unfinished.replace(Unfinished(cards))
    }

    private suspend fun isCancelled(cardReference: String): Boolean = try {
        terminal.cancel(cardReference)
        true
    } catch (_: IOException) {
        false
    }

    suspend fun openShift(cashier: String, floatCents: Long): Unit = change {
        ledger.shift?.let { throw NotPossible("${it.cashier} has not closed the shift yet") }
        if (cashier.isBlank() || cashier.length > MAX_NAME) throw NotPossible("A name has 1 to $MAX_NAME characters")
        write(Kinds.SHIFT_OPENED, ShiftOpenedDto(newId(), cashier, requireCash(floatCents)))
    }

    /** @param amountCents below zero when money leaves the drawer */
    suspend fun moveCash(amountCents: Long, reason: String): Unit = change {
        val shift = needShift()
        if (reason.isBlank() || reason.length > MAX_REASON) {
            throw NotPossible("Say why, in at most $MAX_REASON characters")
        }
        requireCash(amountCents.absoluteValue)
        if (amountCents < 0) shift.requireInDrawer(-amountCents)
        write(Kinds.CASH_MOVED, CashMovedDto(shift.shiftId, shift.cashier, amountCents, reason))
    }

    /** Returns by how much the drawer is off. Below zero, money is missing. */
    suspend fun closeShift(countedCents: Long): Long = change {
        val shift = needShift()
        write(Kinds.SHIFT_CLOSED, ShiftClosedDto(shift.shiftId, shift.cashier, requireCash(countedCents)))
        countedCents - shift.cashCents
    }

    suspend fun sell(cart: Cart, payWith: PayWith, loyalty: Loyalty? = null): Receipt = change {
        val shift = needShift()
        val redemption = loyalty?.let { setAside(it, cart.price().netCents) }
        val priced = cart.price(rewardCents = redemption?.points ?: 0)
        val payment = pay(priced.totalCents(), payWith, terminal::charge)
        val sale = SaleDto(
            saleId = newId(),
            shiftId = shift.shiftId,
            cashier = shift.cashier,
            priceBookVersion = cart.priceBookVersion,
            memberId = loyalty?.memberId,
            redemptionId = redemption?.redemptionId,
            rewardCents = priced.lines.sumOf { it.rewardCents },
            lines = priced.lines.map { it.toMessage() },
            netCents = priced.netCents,
            taxCents = priced.taxCents,
            cashRoundingCents = payment.roundingCents,
            tenders = payment.tenders,
            receiptToken = ReceiptPrinter.newCode(random),
        )
        val at = write(Kinds.SALE, sale)
        printer.print(settings, at, sale, cart.names(), payment.changeCents)
    }

    /** @param maxPoints more than the cart costs would be wasted */
    private suspend fun setAside(loyalty: Loyalty, maxPoints: Long): RedemptionCancelledDto? {
        val points = min(loyalty.spendPoints, maxPoints)
        if (points <= 0) return null
        val redemption = RedemptionCancelledDto(newId(), loyalty.memberId, points)
        unfinished.replace(unfinished.value.copy(redemptions = setOf(redemption)))
        online { redeem(redemption.redemptionId, redemption.memberId, points) }
        return redemption
    }

    suspend fun member(phone: String): MemberDto = online { member(phone) }

    suspend fun join(phone: String, name: String): MemberDto = online { join(phone, name) }

    /** For what only the server knows. */
    private suspend fun <T> online(ask: suspend PosServer.() -> T): T = try {
        server.ask()
    } catch (failure: Unreachable) {
        throw NotPossible("This needs a network. ${failure.message}")
    } catch (refusal: Refused) {
        throw NotPossible(refusal.detail)
    }

    /** @param quantities how many of which line of the receipt */
    suspend fun refund(receiptCode: String, quantities: Map<Int, Int>, payWith: PayWith): Receipt = change {
        val shift = needShift()
        val sale = findSale(receiptCode)
        val sold = sale.lines.associateBy { it.lineNo }
        val lines = quantities.map { (lineNo, quantity) ->
            val line = sold[lineNo] ?: throw NotPossible("The receipt has no line $lineNo")
            val left = line.quantity - line.refundedQuantity
            if (quantity !in 1..left) throw NotPossible("$left of ${line.productName} can be refunded, not $quantity")
            val share = RefundShare.of(line.netCents, line.taxCents, line.quantity, line.refundedQuantity, quantity)
            RefundLineDto(lineNo, quantity, share.netCents, share.taxCents)
        }
        if (lines.isEmpty()) throw NotPossible("Say which lines to refund")
        val payment = pay(lines.sumOf { it.netCents + it.taxCents }, payWith, terminal::payBack)
        payment.tenders.filter { it.card == null }.forEach { shift.requireInDrawer(it.amountCents) }
        val refund = RefundDto(
            refundId = newId(),
            shiftId = shift.shiftId,
            cashier = shift.cashier,
            saleId = sale.saleId,
            lines = lines,
            netCents = lines.sumOf { it.netCents },
            taxCents = lines.sumOf { it.taxCents },
            cashRoundingCents = payment.roundingCents,
            tenders = payment.tenders,
            receiptToken = ReceiptPrinter.newCode(random),
        )
        val at = write(Kinds.REFUND, refund)
        printer.print(settings, at, refund, sold.mapValues { it.value.productName })
    }

    /** At the server, which knows the refunds of all tills. If that does not work, in the journal of this one. */
    suspend fun findSale(receiptCode: String): SoldSaleDto {
        // What is still waiting here has to be there first.
        val problem = when (val status = sync.round()) {
            is Sync.Status.Offline -> status.reason

            is Sync.Status.NeedsHelp -> status.problem

            is Sync.Status.Online -> try {
                return server.saleByReceipt(receiptCode)
            } catch (failure: Unreachable) {
                failure.message
            } catch (refusal: Refused) {
                throw NotPossible(refusal.detail)
            }
        }
        return findSaleHere(receiptCode) ?: throw NotPossible("This till did not make that sale, and: $problem")
    }

    private fun findSaleHere(receiptCode: String): SoldSaleDto? {
        val entries = journal.from(journal.firstSeq, Int.MAX_VALUE)
        val (entry, sale) = entries.asReversed().asSequence()
            .filter { it.kind == Kinds.SALE }
            .map { it to it.content.read<SaleDto>() }
            .firstOrNull { (_, sale) -> sale.receiptToken == receiptCode } ?: return null
        val refunded = entries.filter { it.kind == Kinds.REFUND }
            .map { it.content.read<RefundDto>() }
            .filter { it.saleId == sale.saleId }
            .flatMap { it.lines }
            .groupingBy { it.lineNo }.fold(0) { sum, line -> sum + line.quantity }
        val lines = sale.lines.map {
            val name = prices.products[it.productId]?.name ?: "Something no longer sold"
            SoldLineDto(it.lineNo, name, it.quantity, refunded[it.lineNo] ?: 0, it.netCents, it.taxCents)
        }
        return SoldSaleDto(sale.saleId, entry.occurredAt, lines)
    }

    private class Payment(val tenders: List<TenderDto>, val roundingCents: Long = 0, val changeCents: Long = 0)

    private suspend fun pay(
        totalCents: Long,
        payWith: PayWith,
        card: suspend (reference: String, amountCents: Long) -> CardTerminal.Answer,
    ): Payment = when {
        totalCents == 0L -> Payment(emptyList())
        payWith is PayWith.Cash -> payCash(totalCents, payWith.givenCents)
        else -> payByCard(totalCents, card)
    }

    private fun payCash(totalCents: Long, givenCents: Long?): Payment {
        val rounding = CashRounding.valueOf(settings.store.cashRounding.value).adjustmentCents(totalCents)
        val due = totalCents + rounding
        val given = givenCents ?: due
        if (given < due) throw NotPossible("It costs ${dollars(due)}, so ${dollars(due - given)} are missing")
        // One or two cents are rounded to nothing.
        val tenders = if (due == 0L) emptyList() else listOf(TenderDto(TenderKindDto.CASH, due))
        return Payment(tenders, rounding, given - due)
    }

    private suspend fun payByCard(totalCents: Long, card: suspend (String, Long) -> CardTerminal.Answer): Payment {
        val reference = "till-${newId()}"
        unfinished.replace(unfinished.value.let { it.copy(cards = it.cards + reference) })
        val answer = try {
            card(reference, totalCents)
        } catch (failure: IOException) {
            throw NotPossible("The card terminal does not answer. Whatever it did will be undone. ${failure.message}")
        }
        return when (answer) {
            is CardTerminal.Answer.Approved ->
                Payment(listOf(TenderDto(TenderKindDto.CARD, totalCents, answer.card)))

            is CardTerminal.Answer.Declined -> throw NotPossible("The card was declined: ${answer.reason}")
        }
    }

    private fun PricedCart.Line.toMessage() = SaleLineDto(
        lineNo = lineNo,
        productId = productId,
        quantity = quantity,
        unitPriceCents = unitPriceCents,
        promotionId = promotionId,
        promotionCents = promotionCents,
        rewardCents = rewardCents,
        netCents = netCents,
        taxCents = taxCents,
    )

    private fun needShift(): OpenShift = ledger.shift ?: throw NotPossible("Open a shift first")

    private fun requireCash(cents: Long): Long {
        if (cents !in 0..Pricing.MAX_CART_CENTS) throw NotPossible("${dollars(cents)} do not fit into a drawer")
        return cents
    }

    /** Whoever brings money from elsewhere has to put it into the drawer first, or nobody could count it later. */
    private fun OpenShift.requireInDrawer(cents: Long) {
        if (cents > cashCents) throw NotPossible("There are only ${dollars(cashCents)} in the drawer")
    }

    /** Returns the time of the entry. */
    private inline fun <reified T> write(kind: String, content: T): Instant {
        val entry = journal.append(kind, Json.encodeToJsonElement(content).jsonObject)
        ledger = ledger.after(entry)
        sync.wake()
        return Instant.parse(entry.occurredAt)
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        /** Limits of the contract. */
        private const val MAX_NAME = 60
        private const val MAX_REASON = 200

        /** @param disk where to run what blocks, such as writing to the disk */
        suspend fun open(
            directory: Path,
            server: PosServer,
            terminal: CardTerminal,
            clock: Clock = Clock.systemUTC(),
            disk: CoroutineDispatcher = Dispatchers.IO,
        ): Till {
            if (accessOf(directory) == null) throw NotPossible("Enrol this till first")
            val till = Till(TillDirectory(directory), server, terminal, clock, disk)
            // Whatever a crash has left half done.
            till.change { }
            return till
        }
    }
}
