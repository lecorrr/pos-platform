package platform.pos.api.sales

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import java.time.LocalDate
import java.time.ZoneId

class SalesTest : ApiTest() {
    private val today = LocalDate.now(ZoneId.of("America/New_York"))

    @Test
    fun `a sale is stored as the till made it`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1299)
        val apples = shop.product("Apples", 450, taxCategory = "groceries")
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 2, apples to 1)

        till.hand(sale)

        assertThat(shop.discrepancies()).isEmpty()
        val listed = shop.owner.get("/sales?from=$today&to=$today")["items"].single()
        assertThat(listed["totalCents"].asLong()).isEqualTo(2 * 1299 + 231 + 450)
        val details = shop.owner.get("/sales/${sale["saleId"]}")
        assertThat(details["lines"].values().map { it["productName"].asString() }).containsExactly("Mug", "Apples")
        assertThat(details["taxes"][0]["taxCents"].asLong()).isEqualTo(231)
        assertThat(details["taxes"][1]["taxCents"].asLong()).isZero()
        assertThat(details["tenders"].single()["card"].asString()).isEqualTo("visa 4242")
        assertThat(details["receiptAddress"].asString())
            .isEqualTo("$RECEIPTS_ADDRESS/${shop.merchantId}/${sale["receiptToken"]}")
    }

    @Test
    fun `the day of a sale is the day in the store`() {
        val shop = Shop(http, zone = "America/Los_Angeles").apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()

        // Half past eleven in the evening in Los Angeles.
        till.hand(till.sale(mug to 1).at("2026-12-02T07:30:00Z"))

        assertThat(shop.owner.get("/sales?from=2026-12-01&to=2026-12-01")["items"]).hasSize(1)
        assertThat(shop.owner.get("/sales?from=2026-12-02&to=2026-12-02")["items"]).isEmpty()
    }

    @Test
    fun `the list of sales is paged by time`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        // Some at the very same moment.
        val sales = List(11) { till.sale(mug to 1).at("2026-12-01T12:0${it / 4}:00Z") }
        till.hand(*sales.toTypedArray())

        val seen = mutableListOf<String>()
        var next: String? = null
        do {
            val page = shop.owner.get(
                "/sales?from=2026-12-01&to=2026-12-01&limit=3" + (
                    next?.let {
                        "&after=$it"
                    } ?: ""
                    ),
            )
            seen += page["items"].values().map { it["saleId"].asString() }
            next = page["next"].asString(null)
        } while (next != null)

        assertThat(seen).containsExactlyInAnyOrderElementsOf(sales.map { "${it["saleId"]}" })
        assertThat(seen.last()).isIn(sales.take(4).map { "${it["saleId"]}" })
        assertThat(shop.owner.get("/sales?from=2026-12-02&to=2026-12-01").status).isEqualTo(400)
        assertThat(shop.owner.get("/sales?from=2024-12-02&to=2026-12-01").status).isEqualTo(400)
    }
}
