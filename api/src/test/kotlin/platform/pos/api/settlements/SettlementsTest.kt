package platform.pos.api.settlements

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestAws
import platform.pos.api.TestClock
import platform.pos.api.paidOut
import platform.pos.api.processorRef
import platform.pos.api.settled
import platform.pos.api.totalCents
import platform.pos.api.upload
import java.time.LocalDate

/** Files go the real way: a presigned address, the bucket, a message of S3 in the queue, and the listener. */
class SettlementsTest : ApiTest() {
    private fun Shop.found() = discrepancies().map { it["kind"].asString() }

    @Test
    fun `a file that matches the sales leaves nothing to do`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 2).at("2026-12-01T17:00:00Z")
        val refund = till.refund(sale, 1 to 1).at("2026-12-01T18:00:00Z")
        till.hand(sale, refund)

        val settlement = shop.upload(paidOut("2026-12-02", sale, refund))

        assertThat(settlement["state"].asString()).isEqualTo("IMPORTED")
        assertThat(settlement["payments"].asInt()).isEqualTo(2)
        assertThat(settlement["grossCents"].asLong()).isEqualTo(sale.totalCents - refund.totalCents)
        assertThat(settlement["feeCents"].asLong()).isEqualTo(60)
        assertThat(shop.found()).isEmpty()
        val tender = shop.owner.get("/sales/${sale["saleId"]}")["tenders"].single()
        assertThat(tender["settledOn"].asString()).isEqualTo("2026-12-02")
    }

    @Test
    fun `a payment that no till knows is reported until the sale arrives`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val offline = shop.till().loadPrices()
        val sale = offline.sale(mug to 1).at("2026-12-01T17:00:00Z")

        shop.upload(paidOut("2026-12-02", sale))
        assertThat(shop.found()).containsExactly("PAID_WITHOUT_SALE")

        offline.hand(sale)
        assertThat(shop.found()).isEmpty()
    }

    @Test
    fun `another amount is reported, whichever side came first`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val before = till.sale(mug to 1).at("2026-12-01T17:00:00Z")
        val after = till.sale(mug to 1).at("2026-12-01T18:00:00Z")
        till.hand(before)

        shop.upload(listOf(before, after).map { settled(it.processorRef, 1000, "2026-12-02") })
        till.hand(after)

        val found = shop.discrepancies()
        assertThat(found.map { it["kind"].asString() }).containsExactly("CARD_AMOUNT_DIFFERS", "CARD_AMOUNT_DIFFERS")
        assertThat(
            found.map {
                it["saleId"].asString()
            },
        ).containsExactlyInAnyOrder("${before["saleId"]}", "${after["saleId"]}")
        assertThat(found).allMatch { it["expectedCents"].asLong() == 1089L && it["actualCents"].asLong() == 1000L }
    }

    @Test
    fun `a payment that is missing for more than three days is reported until it comes`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val old = till.sale(mug to 1).at("2026-11-30T17:00:00Z")
        val first = till.sale(mug to 1).at("2026-12-01T17:00:00Z")
        val late = till.sale(mug to 1).at("2026-12-02T17:00:00Z")
        val recent = till.sale(mug to 1).at("2026-12-03T17:00:00Z")
        val fourth = till.sale(mug to 1).at("2026-12-04T17:00:00Z")
        till.hand(old, first, late, recent, fourth)

        shop.upload(paidOut("2026-12-02", first))
        assertThat(shop.found()).describedAs("it is early days").isEmpty()
        shop.upload(paidOut("2026-12-05", fourth))

        // The old one is from before the first file, and the recent one has a day left.
        assertThat(shop.discrepancies().single()["saleId"].asString()).isEqualTo(late["saleId"])
        assertThat(shop.found()).containsExactly("NOT_SETTLED")
        shop.upload(paidOut("2026-12-06", late, recent))
        assertThat(shop.found()).isEmpty()
    }

    @Test
    fun `a file counts once, whatever it is called`() {
        val shop = Shop(http)
        val lines = listOf(settled("pay_000001", 1000, "2026-12-01"))
        shop.upload(lines, "first.csv")

        val again = shop.upload(lines, "copy.csv")
        val overlapping = shop.upload(lines + settled("pay_000002", 500, "2026-12-01"))

        assertThat(again["state"].asString()).isEqualTo("REJECTED")
        assertThat(again["rejection"].asString()).isEqualTo("This file was imported before, as first.csv")
        assertThat(overlapping["rejection"].asString()).isEqualTo("Paid out in another file already: pay_000001")
        assertThat(shop.found()).containsExactly("PAID_WITHOUT_SALE")
    }

    @Test
    fun `a file that makes no sense is rejected with the reason`() {
        val shop = Shop(http)

        val settlement = shop.upload(listOf("pay_000001,yesterday,1.00,0.10"))

        assertThat(settlement["state"].asString()).isEqualTo("REJECTED")
        assertThat(settlement["rejection"].asString()).startsWith("Line 2: 'yesterday' is no day")
    }

    /** The latest day of all files decides which payments are missing. */
    @ParameterizedTest
    @ValueSource(strings = ["2062-12-02", "+9999999-12-02"])
    fun `a file from the future is rejected`(day: String) {
        val shop = Shop(http)

        val settlement = shop.upload(listOf(settled("pay_000001", 1000, day)))

        assertThat(settlement["state"].asString()).isEqualTo("REJECTED")
        assertThat(settlement["rejection"].asString()).isEqualTo("$day is yet to come")
    }

    @Test
    fun `where the processor is, it may be tomorrow already`() {
        val shop = Shop(http)
        val tomorrow = LocalDate.now(TestClock).plusDays(1)

        val settlement = shop.upload(listOf(settled("pay_000001", 1000, "$tomorrow")))

        assertThat(settlement["state"].asString()).isEqualTo("IMPORTED")
    }

    @Test
    fun `a file that is no text at all is rejected too`() {
        val shop = Shop(http)

        val settlement = shop.upload(listOf("\u0000".repeat(10_000) + ",2026-12-01,1.00,0.10"))

        assertThat(settlement["state"].asString()).isEqualTo("REJECTED")
        assertThat(settlement["rejection"].asString()).startsWith("Line 2: '\uFFFD").hasSizeLessThan(100)
    }

    @Test
    fun `messages about other objects are ignored`() {
        val shop = Shop(http)
        TestAws.s3.putObject({
            it.bucket(TestAws.SETTLEMENTS_BUCKET).key("settlements/readme.txt")
        }, TestAws.content("Hello"))
        TestAws.sqs.sendMessage {
            it.queueUrl(TestAws.queueUrl(TestAws.SETTLEMENTS_QUEUE)).messageBody("""{"Event":"s3:TestEvent"}""")
        }

        // Whatever is behind them in the queue still gets its turn.
        assertThat(
            shop.upload(listOf(settled("pay_000001", 1000, "2026-12-01")))["state"].asString(),
        ).isEqualTo("IMPORTED")
        TestAws.eventually { "done".takeIf { TestAws.waiting(TestAws.SETTLEMENTS_QUEUE) == 0 } }
    }
}
