package platform.pos.api.reports

import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.authentication.TestingAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.contract.office.RoleDto
import platform.pos.api.platform.Bulkhead
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.sql
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ReportsTest : ApiTest() {
    private val noon = "T17:00:00Z"
    private val december = "from=2026-12-01&to=2026-12-31"

    @Test
    fun `each jurisdiction gets the rate that was in force, on what was not given back`() {
        val shop = Shop(http).apply { taxes("State" to 40_000, "City" to 48_750) }
        val mug = shop.product("Mug", 1000)
        val apples = shop.product("Apples", 450, taxCategory = "groceries")
        val till = shop.till().loadPrices()
        val before = till.sale(mug to 3, apples to 2).at("2026-12-01$noon")
        shop.taxes("State" to 40_000, "City" to 50_000)
        till.loadPrices()
        val after = till.sale(mug to 1).at("2026-12-02$noon")
        // The city gets less of the old rate back, although the new one is in force by now.
        val refund = till.refund(before, 1 to 1, 2 to 1).at("2026-12-03$noon")
        till.hand(before, after, refund)

        val report = shop.owner.get("/reports/sales-tax?$december")

        val lines = report["jurisdictions"].values().map {
            Triple(it["jurisdiction"].asString(), it["taxableCents"].asLong(), it["dueCents"].asLong())
        }
        assertThat(lines).containsExactly(
            Triple("City", 2000L, 98L),
            Triple("City", 1000L, 50L),
            Triple("State", 3000L, 120L),
        )
        assertThat(report["exemptCents"].asLong()).isEqualTo(450)
        assertThat(report["dueCents"].asLong()).isEqualTo(268)
        val collected = listOf(before, after).sumOf { it["taxCents"] as Long } - refund["taxCents"] as Long
        assertThat(report["collectedCents"].asLong()).isEqualTo(collected)
    }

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
            assertThat(shop.owner.get("/reports/sales-tax?$filter")["dueCents"].asLong()).isEqualTo(sales * 89L)
        }
    }

    /** With all connections in the hands of reports, no till of any merchant would get an answer. */
    @Test
    fun `only a few reports run at once, and tills do not wait for them`(@Autowired bulkhead: Bulkhead) {
        val shop = Shop(http).apply { taxes() }
        val till = shop.till()
        val begun = CountDownLatch(3)
        val end = CountDownLatch(1)
        repeat(3) {
            Thread.startVirtualThread {
                bulkhead.execute {
                    begun.countDown()
                    end.await()
                }
            }
        }

        try {
            assertThat(begun.await(10, TimeUnit.SECONDS)).isTrue()
            val report = CompletableFuture.supplyAsync { shop.owner.get("/reports/daily-sales?$december") }
            await().until { bulkhead.waiting > 0 }
            assertThat(till.api.get("/state").status).isEqualTo(200)
            assertThat(report).isNotDone()

            end.countDown()
            assertThat(report.get(10, TimeUnit.SECONDS).status).isEqualTo(200)
        } finally {
            // Otherwise they would stay, and every test of a report behind this one would fail too.
            end.countDown()
        }
    }

    @Test
    fun `PostgreSQL plans for the period that was asked for, however often a report is opened`(
        @Autowired reports: ReportsController,
        @Autowired transactions: MerchantTransactions,
        @Autowired db: JdbcClient,
    ) {
        val owner = OfficePrincipal(Shop(http).merchantId, UUID.randomUUID(), RoleDto.OWNER)
        val day = LocalDate.parse("2026-12-01")
        SecurityContextHolder.getContext().authentication = TestingAuthenticationToken(owner, null)

        // One transaction around all of it, because PostgreSQL only tells a session about its own plans.
        val planned = transactions.read(owner.merchantId) {
            repeat(20) {
                reports.getDailySales(day, day, null)
                reports.getTopProducts(day, day, null, 10)
                reports.getSalesTax(day, day, null)
            }
            db.sql(
                """
                SELECT custom_plans > 0 AS each_time, generic_plans AS once_for_all
                FROM pg_prepared_statements WHERE statement ~ 'refunds.business_date'
                """,
            ).all<Planned>()
        }

        assertThat(planned).hasSize(4).allMatch { it.eachTime && it.onceForAll == 0L }
    }

    private data class Planned(val eachTime: Boolean, val onceForAll: Long)
}
