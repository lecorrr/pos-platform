package platform.pos.api.sales

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestTill

class RefundsTest : ApiTest() {
    private fun Shop.kinds() = discrepancies().map { it["kind"].asString() }

    @Test
    fun `a sale can be refunded piece by piece at any till`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val first = shop.till().loadPrices()
        val second = shop.till()
        val sale = first.sale(mug to 3)
        first.hand(sale)

        first.hand(first.refund(sale, 1 to 1))
        second.hand(second.refund(sale, 1 to 2, refundedBefore = 1))

        assertThat(shop.discrepancies()).isEmpty()
        val details = shop.owner.get("/sales/${sale["saleId"]}")
        assertThat(details["lines"].single()["refundedQuantity"].asInt()).isEqualTo(3)
        assertThat(details["summary"]["refundedCents"]).isEqualTo(details["summary"]["totalCents"])
    }

    @Test
    fun `a refund that arrives before its sale waits for it`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val offline = shop.till().loadPrices()
        val sale = offline.sale(mug to 1)
        val other = shop.till()

        other.hand(other.refund(sale, 1 to 1))
        assertThat(shop.kinds()).containsExactly("REFUND_WITHOUT_SALE")

        offline.hand(sale)
        assertThat(shop.kinds()).isEmpty()
        val closed = shop.discrepancies(open = false).single()
        assertThat(closed["closingNote"].asString()).isEqualTo("The sale has arrived")
        assertThat(closed.has("closedBy")).describedAs("nobody did it").isFalse()
    }

    @Test
    fun `more units than were sold are reported`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 2)
        till.hand(sale, till.refund(sale, 1 to 2))

        till.hand(till.refund(sale, 1 to 1))

        val found = shop.discrepancies().single()
        assertThat(found["kind"].asString()).isEqualTo("REFUND_TOO_LARGE")
        assertThat(found["saleId"].asString()).isEqualTo(sale["saleId"])
        assertThat(found["expectedCents"].asLong()).isEqualTo(2178)
        assertThat(found["actualCents"].asLong()).isEqualTo(2178 + 1089)
    }

    @Test
    fun `more money than was paid is reported, and a cent that comes from rounding is not`() {
        val shop = Shop(http).apply { taxes() }
        val pens = shop.product("Pens", 333)
        val till = shop.till().loadPrices()
        // 2 pens cost 666 and 59 tax. Offline tills each give back 29 or 30 cents of it.
        val fine = till.sale(pens to 2)
        val wrong = till.sale(pens to 2)
        till.hand(fine, wrong)
        val refund = till.refund(wrong, 1 to 1)
        val line = (refund["lines"] as List<*>).single() as Map<*, *>

        till.hand(
            refund.with(
                "lines" to listOf(line + mapOf("netCents" to 334L)),
                "netCents" to 334L,
                "tenders" to paid(334 + 29),
            ),
        )
        val offline = shop.till()
        till.hand(till.refund(fine, 1 to 1))
        offline.hand(offline.refund(fine, 1 to 1))

        assertThat(shop.discrepancies().map { it["saleId"].asString() }).containsExactly("${wrong["saleId"]}")
    }

    @Test
    fun `a line that was never sold is reported`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 1)
        till.hand(sale)
        val refund = till.refund(sale, 1 to 1)
        val line = (refund["lines"] as List<*>).single() as Map<*, *>

        till.hand(refund.with("lines" to listOf(line + mapOf("lineNo" to 7))))

        assertThat(shop.kinds()).containsExactly("REFUND_TOO_LARGE")
    }

    private fun paid(amountCents: Long) = listOf(TestTill.tender(amountCents))
}
