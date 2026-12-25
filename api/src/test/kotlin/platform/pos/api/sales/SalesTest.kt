package platform.pos.api.sales

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import platform.pos.api.ApiTest
import platform.pos.api.Entry
import platform.pos.api.Shop
import platform.pos.api.TestTill
import platform.pos.api.totalCents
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
    fun `a sale from an old price book is right by that price book`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val offline = shop.till().loadPrices()
        shop.product("Mug", 1500)
        shop.taxes("New York State" to 40_000)

        offline.hand(offline.sale(mug to 1))

        assertThat(shop.discrepancies()).isEmpty()
    }

    @Test
    fun `another price than in the price book is stored and reported`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 1)
        val line = (sale["lines"] as List<*>).single() as Map<*, *>
        val cheaper = sale.with(
            "lines" to listOf(line + mapOf("unitPriceCents" to 900, "netCents" to 900)),
            "netCents" to 900,
            "tenders" to listOf(TestTill.tender(989)),
        )

        till.hand(cheaper)

        val found = shop.discrepancies().single()
        assertThat(found["kind"].asString()).isEqualTo("PRICE_DIFFERS")
        assertThat(found["detail"].asString()).endsWith("has another price for Mug")
        assertThat(found["expectedCents"].asLong()).isEqualTo(1089)
        assertThat(found["actualCents"].asLong()).isEqualTo(989)
        assertThat(shop.owner.get("/sales/${sale["saleId"]}")["summary"]["totalCents"].asLong()).isEqualTo(989)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("contradictions")
    fun `a sale whose own numbers disagree goes into quarantine`(
        name: String,
        change: (Entry) -> Entry,
        reason: String,
    ) {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val cup = shop.product("Cup", 500)
        val till = shop.till().loadPrices()

        val answer = till.send(change(till.sale(mug to 1, cup to 2)))

        assertThat(answer["quarantined"].single()["reason"].asString()).describedAs(name).contains(reason)
        assertThat(shop.owner.get("/sales?from=$today&to=$today")["items"]).isEmpty()
    }

    @Test
    fun `cash is rounded to the nickel, and only cash`() {
        val shop = Shop(http, cashRounding = "NEAREST_NICKEL").apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val cash = till.sale(mug to 1, cash = true)
        assertThat(cash.totalCents).isEqualTo(1089)

        till.hand(cash.with("cashRoundingCents" to 1, "tenders" to listOf(TestTill.tender(1090, cash = true))))
        val card = till.sale(mug to 1).with("cashRoundingCents" to 1, "tenders" to listOf(TestTill.tender(1090)))

        assertThat(till.send(card)["quarantined"].single()["reason"].asString()).contains("cash rounding without cash")
        assertThat(shop.owner.get("/sales/${cash["saleId"]}")["cashRoundingCents"].asLong()).isEqualTo(1)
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

    @Test
    fun `any till finds a sale by the code on its receipt`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val sold = shop.till().loadPrices()
        val sale = sold.sale(mug to 3)
        sold.hand(sale)
        val other = shop.till()
        other.hand(other.refund(sale, 1 to 1))

        val found = other.api.get("/sales/${sale["receiptToken"]}")

        assertThat(found["saleId"].asString()).isEqualTo(sale["saleId"])
        assertThat(found["lines"].single()["quantity"].asInt()).isEqualTo(3)
        assertThat(found["lines"].single()["refundedQuantity"].asInt()).isEqualTo(1)
        assertThat(other.api.get("/sales/${TestTill.receiptToken()}").status).isEqualTo(404)
        assertThat(Shop(http).till().api.get("/sales/${sale["receiptToken"]}").status).isEqualTo(404)
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        private val Entry.lines get() = content["lines"] as List<Map<String, Any?>>

        private fun Entry.withLine(vararg changes: Pair<String, Any?>) =
            with("lines" to listOf(lines.first() + changes) + lines.drop(1))

        private fun case(name: String, reason: String, change: (Entry) -> Entry) = arrayOf<Any>(name, change, reason)

        @JvmStatic
        fun contradictions() = listOf(
            case("line does not add up", "line 1: net") { it.withLine("netCents" to 999) },
            case("net is not the sum", "net: 2001") { it.with("netCents" to 2001) },
            case("tax is not the sum", "tax: 0") { it.with("taxCents" to 0) },
            case("reward is not the sum", "reward: 5") { it.with("rewardCents" to 5) },
            case("paid too little", "tenders:") { it.with("tenders" to listOf(TestTill.tender(1))) },
            case("saved without a promotion", "belong together") {
                it.withLine("promotionCents" to 100, "netCents" to 900)
            },
            case("a line twice", "line 1 is there twice") { it.with("lines" to it.lines + it.lines.first()) },
            case("a product twice", "is there twice") {
                it.with("lines" to it.lines + (it.lines.first() + ("lineNo" to 3)))
            },
            case("card without details", "card details") {
                it.with("tenders" to listOf(mapOf("kind" to "CARD", "amountCents" to it.totalCents)))
            },
            case("no lines", "lines") { it.with("lines" to emptyList<Any>()) },
            case("a negative amount", "netCents") { it.with("netCents" to -5) },
            case("a receipt code that can be guessed", "receiptToken") { it.with("receiptToken" to "1") },
            case("a field is missing", "does not fit SALE") { it.without("saleId") },
            case("an amount is missing, which is not zero", "does not fit SALE") { it.without("netCents") },
            case("a field is null", "does not fit SALE") { it.with("saleId" to null) },
        )
    }
}
