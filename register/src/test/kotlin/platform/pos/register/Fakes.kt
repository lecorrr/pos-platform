package platform.pos.register

import platform.pos.register.contract.CardPaymentDto
import platform.pos.register.contract.CashRoundingDto
import platform.pos.register.contract.EnrolmentDto
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.JournalReceiptDto
import platform.pos.register.contract.MemberDto
import platform.pos.register.contract.PriceBookChangesDto
import platform.pos.register.contract.PricedProductDto
import platform.pos.register.contract.PromotionDto
import platform.pos.register.contract.PromotionKindDto
import platform.pos.register.contract.RedemptionDto
import platform.pos.register.contract.RegisterStateDto
import platform.pos.register.contract.RegisterStoreDto
import platform.pos.register.contract.SoldSaleDto
import platform.pos.register.contract.StoreTaxCategoryDto
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class MovableClock(var now: Instant = Instant.parse("2026-12-01T15:00:00Z")) : Clock() {
    override fun instant() = now
    override fun getZone(): ZoneOffset = ZoneOffset.UTC
    override fun withZone(zone: java.time.ZoneId) = throw UnsupportedOperationException()
}

fun product(sku: String, priceCents: Long, category: String = "general", barcode: String? = null) =
    PricedProductDto(UUID.randomUUID().toString(), sku, "The $sku", category, priceCents, barcode)

/** Follows the contract like the real server, from the memory of this process. The real one is tested in `api`. */
class FakeServer : PosServer {
    val mug = product("MUG", 12_50, barcode = "4006381333931")
    val tea = product("TEA", 4_99, category = "groceries")
    var prices = PriceBookChangesDto(
        version = 3,
        complete = true,
        products = listOf(mug, tea),
        retiredProductIds = emptyList(),
        promotions = listOf(
            PromotionDto(
                UUID.randomUUID().toString(),
                tea.productId,
                "3 for $12",
                PromotionKindDto.MULTI_BUY,
                groupSize = 3,
                groupPriceCents = 12_00,
            ),
        ),
        retiredPromotionIds = emptyList(),
        taxCategories = listOf(StoreTaxCategoryDto("general", 88_750), StoreTaxCategoryDto("groceries", 0)),
    )
    val journal = mutableListOf<JournalEntryDto>()
    val sales = mutableMapOf<String, SoldSaleDto>()
    val redeemed = mutableMapOf<String, Long>()
    var state = RegisterStateDto(
        merchantId = UUID.randomUUID().toString(),
        merchantName = "Mia's Mugs",
        registerId = UUID.randomUUID().toString(),
        registerName = "Till 1",
        lastSeq = 0,
        priceBookVersion = 3,
        store = RegisterStoreDto(
            UUID.randomUUID().toString(),
            "Brooklyn",
            "1 Main St, Brooklyn, NY",
            "America/New_York",
            CashRoundingDto.NONE,
        ),
        pointsPerDollar = 1,
        receiptsAddress = "https://receipts.example.com/a-merchant",
    )

    /** Each call takes the next one of these, if there is one. With null all goes well. */
    val troubles = ArrayDeque<Trouble?>()
    var calls = 0
    var batches = 0

    enum class Trouble { NOT_REACHED, ANSWER_LOST }

    var refusal: Refused? = null
    var isDown = false

    override var clockAhead: Duration? = null

    private fun <T> call(answer: () -> T): T {
        calls++
        val trouble = if (isDown) Trouble.NOT_REACHED else troubles.removeFirstOrNull()
        if (trouble == Trouble.NOT_REACHED) throw Unreachable("No network")
        refusal?.let { throw it }
        return answer().also { if (trouble == Trouble.ANSWER_LOST) throw Unreachable("The answer got lost") }
    }

    override suspend fun enrol(code: String) = call { EnrolmentDto("secret", currentState()) }

    private fun lastSeq() = journal.lastOrNull()?.seq ?: state.lastSeq

    private fun currentState() = state.copy(lastSeq = lastSeq(), priceBookVersion = prices.version)

    override suspend fun state() = call { currentState() }

    override suspend fun priceBook(since: Long) = call { prices }

    override suspend fun append(entries: List<JournalEntryDto>) = call {
        batches++
        check(entries.size in 1..200)
        val expected = lastSeq() + 1
        if (entries.first().seq > expected) throw Refused(409, "journal-gap", "Send from $expected", expected)
        for (entry in entries) {
            val known = journal.find { it.seq == entry.seq }
            if (known == null) journal += entry
            if (known != null && known != entry) throw Refused(409, "journal-fork", "Entry ${entry.seq} differs")
        }
        JournalReceiptDto(lastSeq(), emptyList())
    }

    override suspend fun saleByReceipt(receiptToken: String) = call {
        sales[receiptToken] ?: throw Refused(404, "sale-not-found", "There is no such sale")
    }

    override suspend fun member(phone: String) = call { MemberDto(UUID.randomUUID().toString(), "Max", 500) }

    override suspend fun join(phone: String, name: String) = call { MemberDto(UUID.randomUUID().toString(), name, 0) }

    override suspend fun redeem(redemptionId: String, memberId: String, points: Long) = call {
        if (points > 500) throw Refused(409, "not-enough-points", "The member does not have $points points")
        redeemed[redemptionId] = points
        RedemptionDto(redemptionId, points, 500 - points)
    }

    fun kinds() = journal.map { it.kind }
}

/** A terminal whose cable can be pulled. */
class FakeTerminal : CardTerminal {
    /** What the customer has paid, by reference. Below zero for money given back. */
    val payments = mutableMapOf<String, Long>()
    var isDown = false
    var answerGetsLost = false
    var declines = false

    private fun answer(reference: String, cents: Long): CardTerminal.Answer {
        if (isDown) throw IOException("cable")
        if (declines) return CardTerminal.Answer.Declined("no money")
        payments[reference] = cents
        if (answerGetsLost) throw IOException("cable")
        return CardTerminal.Answer.Approved(CardPaymentDto(reference, "visa", "4242"))
    }

    override suspend fun charge(reference: String, amountCents: Long) = answer(reference, amountCents)

    override suspend fun payBack(reference: String, amountCents: Long) = answer(reference, -amountCents)

    override suspend fun cancel(reference: String) {
        if (isDown) throw IOException("cable")
        payments -= reference
    }
}
