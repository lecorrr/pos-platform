package platform.pos.api.reports

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop

class ReportsTest : ApiTest() {
    private val noon = "T17:00:00Z"
    private val december = "from=2026-12-01&to=2026-12-31"

    @Test
    fun `a day has its sales, its refunds, and what came in`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val card = till.sale(mug to 2).at("2026-12-01$noon")
        val cash = till.sale(mug to 1, cash = true).at("2026-12-01$noon")
        val refund = till.refund(card, 1 to 1, cash = true).at("2026-12-02$noon")
        till.hand(card, cash, refund)

        val days = shop.owner.get("/reports/daily-sales?$december").body

        assertThat(days.values().map { it["day"].asString() }).containsExactly("2026-12-01", "2026-12-02")
        with(days[0]) {
            assertThat(this["sales"].asInt()).isEqualTo(2)
            assertThat(this["netCents"].asLong()).isEqualTo(3000)
            assertThat(this["cardCents"].asLong()).isEqualTo(2178)
            assertThat(this["cashCents"].asLong()).isEqualTo(1089)
        }
        with(days[1]) {
            assertThat(this["sales"].asInt()).describedAs("a day with refunds only").isZero()
            assertThat(this["refundNetCents"].asLong()).isEqualTo(1000)
            assertThat(this["cashCents"].asLong()).isEqualTo(-1089)
            assertThat(this["cardCents"].asLong()).isZero()
        }
    }

    @Test
    fun `products are ranked by what they brought in after refunds`() {
        val shop = Shop(http).apply { taxes() }
        val chair = shop.product("Chair", 10_000)
        val mug = shop.product("Mug", 1000)
        val pen = shop.product("Pen", 200)
        val till = shop.till().loadPrices()
        val chairs = till.sale(chair to 2)
        till.hand(chairs, till.sale(mug to 5, pen to 3), till.refund(chairs, 1 to 2))

        val today = chairs.occurredAt.toString().take(10)
        val yesterday = chairs.occurredAt.minusSeconds(86_400).toString().take(10)
        val top = shop.owner.get("/reports/top-products?from=$yesterday&to=$today&limit=2").body

        assertThat(top.values().map { it["name"].asString() }).containsExactly("Mug", "Pen")
        assertThat(top[0]["quantity"].asInt()).isEqualTo(5)
        assertThat(top[0]["netCents"].asLong()).isEqualTo(5000)
    }

    @Test
    fun `every report can be asked for one store`() {
        val shop = Shop(http).apply { taxes() }
        val queens = mapOf(
            "name" to "Queens",
            "address" to "1",
            "timeZone" to "America/New_York",
            "cashRounding" to "NONE",
        )
        val other = shop.owner.post("/stores", queens)["storeId"].asString()
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        till.hand(till.sale(mug to 1).at("2026-12-01$noon"))

        for ((store, sales) in mapOf(shop.storeId to 1, other to 0)) {
            val filter = "$december&storeId=$store"
            assertThat(shop.owner.get("/reports/daily-sales?$filter").body).hasSize(sales)
            assertThat(shop.owner.get("/reports/top-products?$filter").body).hasSize(sales)
        }
    }
}
