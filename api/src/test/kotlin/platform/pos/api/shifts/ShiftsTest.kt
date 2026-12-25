package platform.pos.api.shifts

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.totalCents

class ShiftsTest : ApiTest() {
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
