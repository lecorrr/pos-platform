package platform.pos.register

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import platform.pos.register.contract.CashRoundingDto
import platform.pos.register.contract.RefundDto
import platform.pos.register.contract.SaleDto
import platform.pos.register.contract.ShiftClosedDto
import platform.pos.register.contract.TenderKindDto
import java.nio.file.Path

class TillTest {
    @TempDir
    private lateinit var directory: Path
    private val clock = MovableClock()
    private val server = FakeServer()
    private val terminal = FakeTerminal()
    private lateinit var till: Till

    @BeforeEach
    fun start() = runBlocking {
        enrol(directory, "https://pos.example.com", "K7QF-42MD-XW3A", server)
        till = open()
        till.sync.round()
        till.openShift("Mia", 100_00)
    }

    @AfterEach
    fun stop() = till.close()

    private suspend fun open() = Till.open(directory, server, terminal, clock, Dispatchers.Unconfined)

    /** As if somebody had pulled the plug and started the till again. */
    private suspend fun restart() {
        till.close()
        till = open()
    }

    private fun cart(vararg items: Pair<String, Int>) =
        till.newCart().apply { items.forEach { (code, quantity) -> add(code, quantity) } }

    private suspend fun lastSale(): SaleDto {
        till.sync.round()
        return server.journal.last { it.kind == Kinds.SALE }.content.read()
    }

    private suspend fun refusal(action: suspend () -> Unit): String =
        assertThrows<NotPossible> { runBlocking { action() } }.message.orEmpty()

    @Test
    fun `a cash sale without a network`() = runBlocking<Unit> {
        server.isDown = true

        val receipt = till.sell(cart("mug" to 1, "tea" to 3), PayWith.Cash(givenCents = 30_00))

        // 12.50 + 3 for 12.00, and 8.875 % of 12.50
        assertThat(receipt.changeCents).isEqualTo(30_00 - 25_61)
        assertThat(till.shift?.cashCents).isEqualTo(100_00 + 25_61)
        assertThat(receipt.text.lines()).allMatch { it.length <= 42 || it.startsWith("https://") }
        assertThat(receipt.text)
            .contains("Mia's Mugs", "you save $2.97", "Dec 1, 2026 10:00 AM", receipt.code)
            .containsPattern("""Total +\$25\.61\nCash +\$30\.00\nChange +\$4\.39\n""")

        server.isDown = false
        val sale = lastSale()
        assertThat(sale.netCents to sale.taxCents).isEqualTo(24_50L to 1_11L)
        assertThat(sale.tenders.single().amountCents).isEqualTo(25_61)
        assertThat(sale.priceBookVersion).isEqualTo(3)
        assertThat(sale.receiptToken).isEqualTo(receipt.code).matches("[a-z2-7]{26}")
        assertThat(server.kinds()).containsExactly(Kinds.SHIFT_OPENED, Kinds.SALE)
    }

    @Test
    fun `cash is rounded to a nickel where the store wants it, a card is not`() = runBlocking<Unit> {
        server.state = server.state.run { copy(store = store.copy(cashRounding = CashRoundingDto.NEAREST_NICKEL)) }
        till.sync.round()

        till.sell(cart("mug" to 1), PayWith.Cash())
        assertThat(lastSale().tenders.single().amountCents).isEqualTo(13_60)
        assertThat(lastSale().cashRoundingCents).isEqualTo(-1)

        till.sell(cart("mug" to 1), PayWith.Card)
        assertThat(lastSale().tenders.single().amountCents).isEqualTo(13_61)
        assertThat(lastSale().cashRoundingCents).isEqualTo(0)
    }

    @Test
    fun `a cart keeps the prices it was started with`() = runBlocking<Unit> {
        val cart = cart("mug" to 1)
        server.prices = server.prices.copy(version = 4, products = listOf(server.mug.copy(priceCents = 99_00)))
        till.sync.round()

        till.sell(cart, PayWith.Cash())
        assertThat(lastSale().netCents to lastSale().priceBookVersion).isEqualTo(12_50L to 3L)
        till.sell(cart("mug" to 1), PayWith.Cash())
        assertThat(lastSale().netCents to lastSale().priceBookVersion).isEqualTo(99_00L to 4L)
        assertThat(refusal { cart("tea" to 1) }).contains("tea")
    }

    @Test
    fun `what cannot be sold is refused, and nothing is written`() = runBlocking<Unit> {
        val before = server.also { till.sync.round() }.journal.size

        assertThat(refusal { cart("nonsense" to 1) }).contains("nonsense")
        assertThat(refusal { cart("mug" to 0) }).contains("0 pieces")
        assertThat(refusal { till.sell(cart(), PayWith.Cash()) }).contains("empty")
        assertThat(refusal { till.sell(cart("mug" to 9_999), PayWith.Cash(1)) }).contains("missing")
        assertThat(refusal { till.sell(cart("mug" to 1), PayWith.Cash(13_60)) }).contains("$0.01 are missing")
        assertThat(refusal { till.openShift("Max", 0) }).contains("Mia has not closed")
        assertThat(refusal { till.moveCash(5, " ") }).contains("Say why")
        assertThat(refusal { till.closeShift(-1) }).contains("-$0.01")

        till.sync.round()
        assertThat(server.journal).hasSize(before)
    }

    @Test
    fun `the drawer is counted against what should be in it, also after a restart`() = runBlocking<Unit> {
        till.sell(cart("mug" to 1), PayWith.Cash())
        till.sell(cart("mug" to 1), PayWith.Card)
        till.moveCash(-50_00, "to the bank")
        restart()

        assertThat(till.shift?.cashCents).isEqualTo(100_00 + 13_61 - 50_00)
        assertThat(till.closeShift(63_00)).isEqualTo(-61)
        till.sync.round()
        assertThat(server.journal.last().content.read<ShiftClosedDto>().countedCents).isEqualTo(63_00)
        assertThat(refusal { till.sell(cart("mug" to 1), PayWith.Cash()) }).contains("Open a shift")
    }

    @Test
    fun `a drawer gives only what is in it`() = runBlocking<Unit> {
        val receipt = till.sell(cart("mug" to 10), PayWith.Card)
        server.isDown = true

        assertThat(refusal { till.refund(receipt.code, mapOf(1 to 10), PayWith.Cash()) }).contains("only $100.00")
        assertThat(refusal { till.moveCash(-100_01, "to the bank") }).contains("only $100.00")
        assertThat(till.shift?.cashCents).isEqualTo(100_00)

        till.moveCash(50_00, "from the safe")
        till.refund(receipt.code, mapOf(1 to 10), PayWith.Cash())
        assertThat(till.shift?.cashCents).isEqualTo(150_00 - 136_09)
    }

    @Test
    fun `a declined card or a pulled cable charges nobody, and cash still works`() = runBlocking<Unit> {
        terminal.declines = true
        assertThat(refusal { till.sell(cart("mug" to 1), PayWith.Card) }).contains("no money")
        terminal.declines = false

        terminal.answerGetsLost = true
        assertThat(refusal { till.sell(cart("mug" to 1), PayWith.Card) }).contains("does not answer")
        assertThat(terminal.payments).describedAs("undone at once").isEmpty()

        // The terminal takes the money and is gone. It can only be undone when it is back.
        terminal.payments["till-1"] = 13_61
        terminal.isDown = true
        directory.resolve("unfinished.json").replaceContent("""{"cards":["till-1"]}""")
        restart()
        till.sell(cart("mug" to 1), PayWith.Cash())
        assertThat(terminal.payments).hasSize(1)
        terminal.isDown = false
        till.sell(cart("mug" to 1), PayWith.Cash())
        assertThat(terminal.payments).isEmpty()
    }

    @Test
    fun `after a crash, a payment without a sale is undone and one with a sale is not`() = runBlocking<Unit> {
        till.sell(cart("mug" to 1), PayWith.Card)
        val paid = terminal.payments.keys.single()
        till.close()
        // The sale was written, and the till died before it tidied up.
        directory.resolve("unfinished.json").replaceContent("""{"cards":["$paid"]}""")
        till = open()
        assertThat(terminal.payments.keys).containsExactly(paid)

        till.close()
        terminal.payments["till-2"] = 5_00
        directory.resolve("unfinished.json").replaceContent("""{"cards":["till-2"]}""")
        till = open()
        assertThat(terminal.payments.keys).containsExactly(paid)
    }

    @Test
    fun `points pay for a sale, and what the cart does not need is not spent`() = runBlocking<Unit> {
        till.sell(cart("mug" to 1), PayWith.Cash(), Loyalty("max", spendPoints = 250))
        val sale = lastSale()
        assertThat(sale.rewardCents to sale.netCents).isEqualTo(2_50L to 10_00L)
        assertThat(sale.taxCents).describedAs("the store pays the reward, so it lowers the tax").isEqualTo(89)
        assertThat(server.redeemed).containsEntry(sale.redemptionId, 250)

        till.sell(cart("tea" to 1), PayWith.Cash(), Loyalty("max", spendPoints = 500))
        val free = lastSale()
        assertThat(server.redeemed).containsEntry(free.redemptionId, 499)
        assertThat(free.netCents to free.tenders).isEqualTo(0L to emptyList<Any>())

        till.sell(cart("tea" to 1), PayWith.Cash(), Loyalty("max"))
        assertThat(lastSale().memberId to lastSale().redemptionId).isEqualTo("max" to null)
        assertThat(server.kinds()).doesNotContain(Kinds.REDEMPTION_CANCELLED)
    }

    @Test
    fun `points of a sale that did not happen are given back`() = runBlocking<Unit> {
        val mugWithPoints: suspend (PayWith) -> Unit = { till.sell(cart("mug" to 1), it, Loyalty("max", 100)) }

        server.troubles += FakeServer.Trouble.ANSWER_LOST
        assertThat(refusal { mugWithPoints(PayWith.Cash()) }).contains("needs a network")
        terminal.declines = true
        assertThat(refusal { mugWithPoints(PayWith.Card) }).contains("declined")
        assertThat(refusal { mugWithPoints(PayWith.Cash(givenCents = 1)) }).contains("missing")
        assertThat(server.redeemed).hasSize(3)

        till.sync.round()
        assertThat(server.kinds().filter { it == Kinds.REDEMPTION_CANCELLED }).hasSize(3)
        val cancelled = server.journal.filter { it.kind == Kinds.REDEMPTION_CANCELLED }
        assertThat(cancelled.map { it.content["redemptionId"].toString().trim('"') })
            .containsExactlyElementsOf(server.redeemed.keys)

        // A clear no needs no undoing, but undoing it does no harm either.
        assertThat(refusal { till.sell(cart("mug" to 1), PayWith.Cash(), Loyalty("max", 501)) }).contains("501")
    }

    @Test
    fun `refunds without a network, in steps, never more than was sold`() = runBlocking<Unit> {
        server.isDown = true
        val receipt = till.sell(cart("tea" to 1, "mug" to 3), PayWith.Cash())
        clock.now = clock.now.plusSeconds(86_400)
        restart()

        till.refund(receipt.code, mapOf(2 to 1), PayWith.Cash())
        val second = till.refund(receipt.code, mapOf(2 to 2), PayWith.Card)
        assertThat(second.text).contains("REFUND", "2 x The MUG", "visa 4242")
        assertThat(refusal { till.refund(receipt.code, mapOf(2 to 1), PayWith.Cash()) }).contains("0 of The MUG")
        assertThat(refusal { till.refund(receipt.code, mapOf(7 to 1), PayWith.Cash()) }).contains("no line 7")
        assertThat(refusal { till.refund("a".repeat(26), mapOf(1 to 1), PayWith.Cash()) }).contains("No network")

        server.isDown = false
        till.sync.round()
        val refunds = server.journal.filter { it.kind == Kinds.REFUND }.map { it.content.read<RefundDto>() }
        val mugs = server.journal.last { it.kind == Kinds.SALE }.content.read<SaleDto>().lines.last()
        assertThat(refunds.sumOf { it.netCents } to refunds.sumOf { it.taxCents })
            .isEqualTo(mugs.netCents to mugs.taxCents)
        assertThat(refunds.map { it.tenders.single().kind }).containsExactly(TenderKindDto.CASH, TenderKindDto.CARD)
        assertThat(terminal.payments.values).containsExactly(-refunds.last().run { netCents + taxCents })
    }

    @Test
    fun `a till that was never enrolled says so`(@TempDir other: Path) = runBlocking<Unit> {
        assertThat(refusal { Till.open(other, server, terminal) }).contains("Enrol")
    }
}
