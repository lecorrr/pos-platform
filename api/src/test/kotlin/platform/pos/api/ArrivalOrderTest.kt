package platform.pos.api

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors

/**
 * A sale, two refunds of it from other tills and two settlement files, in all 120 orders. What the office sees at the
 * end must not depend on who was offline for how long.
 */
class ArrivalOrderTest : ApiTest() {
    private data class Outcome(val discrepancies: List<String>, val points: Long, val refundedCents: Long)

    @Test
    fun `every order of arrival has the same outcome`() {
        val orders = permutations((0..4).toList())

        val outcomes = Executors.newFixedThreadPool(8).use { threads ->
            orders.map { threads.submit<Outcome> { play(it) } }.map { it.get() }
        }

        assertThat(orders).hasSize(120)
        assertThat(outcomes.first().discrepancies).containsExactly(
            "CARD_AMOUNT_DIFFERS of the sale: 3266 expected, 3000 found",
            "NOT_SETTLED of the sale: -1088 expected, null found",
            "PAID_WITHOUT_SALE of nothing: null expected, 777 found",
            "REFUND_TOO_LARGE of the sale: 3266 expected, 4354 found",
        )
        assertThat(outcomes.first().points).isZero()
        assertThat(orders.zip(outcomes).groupBy({ it.second }, { it.first }))
            .describedAs("orders by outcome").hasSize(1)
    }

    private fun play(order: List<Int>): Outcome {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val seller = shop.till().loadPrices()
        val member = seller.api.post("/members", mapOf("phone" to "+12125550123", "name" to "Mia"))
        val sale = seller.sale(mug to 3, memberId = member["memberId"].asString()).at("2026-12-01T17:00:00Z")
        val second = shop.till()
        val all = second.refund(sale, 1 to 3).at("2026-12-03T17:00:00Z")
        val third = shop.till()
        val tooMuch = third.refund(sale, 1 to 1).at("2026-12-04T17:00:00Z")

        val arrivals = listOf<() -> Unit>(
            { seller.hand(sale) },
            { second.hand(all) },
            { third.hand(tooMuch) },
            { shop.upload(listOf(settled(sale.processorRef, 3000, "2026-12-02"))) },
            { shop.upload(paidOut("2026-12-10", all) + settled("pay_of_nobody", 777, "2026-12-10")) },
        )
        order.forEach { arrivals[it]() }

        val found = shop.discrepancies().map {
            val about = if (it.path("saleId").asString("") == sale["saleId"]) "the sale" else "nothing"
            val expected = it.path("expectedCents").asString(null)
            val actual = it.path("actualCents").asString(null)
            "${it["kind"].asString()} of $about: $expected expected, $actual found"
        }
        val points = seller.api.post("/members/lookup", mapOf("phone" to "+12125550123"))["points"].asLong()
        val refunded = shop.owner.get("/sales/${sale["saleId"]}")["summary"]["refundedCents"].asLong()
        return Outcome(found.sorted(), points, refunded)
    }

    private fun <T> permutations(items: List<T>): List<List<T>> = if (items.isEmpty()) {
        listOf(emptyList())
    } else {
        items.flatMap { first ->
            permutations(items - first).map {
                listOf(first) +
                    it
            }
        }
    }
}
