package platform.pos.api.shifts

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.totalCents

class ShiftsTest : ApiTest() {
    @Test
    fun `the drawer holds the float, the cash taken and paid back, and what was moved`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val open = till.openShift(floatCents = 10_000)
        val cash = till.sale(mug to 2, cash = true)
        val card = till.sale(mug to 1)
        val refund = till.refund(cash, 1 to 1, cash = true)
        val move = till.moveCash(-5_000)
        val expected = 10_000 + cash.totalCents - refund.totalCents - 5_000

        till.hand(open, cash, card, refund, move, till.closeShift(expected))

        val shift = shop.owner.get("/shifts")["items"].single()
        assertThat(shift["expectedCents"].asLong()).isEqualTo(expected)
        assertThat(shift["countedCents"].asLong()).isEqualTo(expected)
        assertThat(shift["openedBy"].asString()).isEqualTo("Ana")
        assertThat(shop.discrepancies()).isEmpty()
    }

    @Test
    fun `a drawer may be off by a dollar`() {
        val shop = Shop(http)
        val fine = shop.till()
        val short = shop.till()

        fine.hand(fine.openShift(10_000), fine.closeShift(9_900))
        short.hand(short.openShift(10_000), short.closeShift(9_899))

        val found = shop.discrepancies().single()
        assertThat(found["kind"].asString()).isEqualTo("DRAWER_DIFFERS")
        assertThat(found["registerId"].asString()).isEqualTo(short.registerId)
        assertThat(found["expectedCents"].asLong()).isEqualTo(10_000)
        assertThat(found["actualCents"].asLong()).isEqualTo(9_899)
    }

    @Test
    fun `cash that comes out of quarantine later is counted in`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 1, cash = true)
        // Nobody opened the shift, so closing it fails. When it is tried again, the sale is in the drawer.
        till.send(sale, till.closeShift(10_000 + sale.totalCents), till.openShift())
        val closing = shop.discrepancies().single()["discrepancyId"].asString()

        shop.owner.post("/discrepancies/$closing/retry")

        assertThat(shop.owner.get("/shifts")["items"].single()["expectedCents"].asLong())
            .isEqualTo(10_000 + sale.totalCents)
        assertThat(shop.discrepancies()).isEmpty()
    }

    @Test
    fun `a shift is closed once, and by its own till`() {
        val shop = Shop(http)
        val till = shop.till()
        val other = shop.till()
        till.hand(till.openShift(), till.closeShift(10_000))

        val again = till.send(till.closeShift(1))
        val foreign = other.send(other.closeShift(1).with("shiftId" to till.shiftId))

        assertThat(again["quarantined"].single()["reason"].asString()).contains("no open shift")
        assertThat(foreign["quarantined"].single()["reason"].asString()).contains("no open shift")
        assertThat(shop.owner.get("/shifts")["items"].single()["countedCents"].asLong()).isEqualTo(10_000)
    }

    @Test
    fun `shifts are paged, the latest first`() {
        val shop = Shop(http)
        val shifts = List(5) { shop.till() }.onEach { it.hand(it.openShift()) }.map { it.shiftId }

        val first = shop.owner.get("/shifts?limit=3")
        val rest = shop.owner.get("/shifts?limit=3&after=${first["next"].asString()}")

        val seen = (first["items"].values() + rest["items"].values()).map { it["shiftId"].asString() }
        assertThat(seen).isEqualTo(shifts.reversed())
        assertThat(rest.body.has("next")).isFalse()
    }
}
