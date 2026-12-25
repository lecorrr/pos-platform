package platform.pos.api.loyalty

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestTill

class LoyaltyTest : ApiTest() {
    private val phone = "+12125550123"

    private fun TestTill.join() = api.post("/members", mapOf("phone" to phone, "name" to "Mia"))["memberId"].asString()

    private fun TestTill.points() = api.post("/members/lookup", mapOf("phone" to phone))["points"].asLong()

    /** A member with 100 points, from a sale of 100 dollars. */
    private class Joined(val shop: Shop, val till: TestTill, val memberId: String, val chair: String)

    private fun joined(): Joined {
        val shop = Shop(http).apply { taxes() }
        val chair = shop.product("Chair", 10_000)
        val till = shop.till().loadPrices()
        val memberId = till.join()
        till.hand(till.sale(chair to 1, memberId = memberId))
        assertThat(till.points()).isEqualTo(100)
        return Joined(shop, till, memberId, chair)
    }

    @Test
    fun `a member is known by phone, once per merchant`() {
        val shop = Shop(http)
        val till = shop.till()
        till.join()

        assertThat(till.api.post("/members", mapOf("phone" to phone, "name" to "Mia")).code).isEqualTo("phone-in-use")
        assertThat(till.api.post("/members", mapOf("phone" to "555", "name" to "Mia")).status).isEqualTo(400)
        val elsewhere = Shop(http).till().api
        assertThat(elsewhere.post("/members/lookup", mapOf("phone" to phone)).status).isEqualTo(404)
    }

    @Test
    fun `whole dollars before tax earn points`() {
        val shop = Shop(http).apply { taxes() }
        val pen = shop.product("Pen", 199)
        val till = shop.till().loadPrices()
        val memberId = till.join()

        till.hand(till.sale(pen to 3, memberId = memberId), till.sale(pen to 1))

        assertThat(till.points()).isEqualTo(5)
    }

    @Test
    fun `a refund takes back the points of what is refunded`() {
        val shop = Shop(http).apply { taxes() }
        val pen = shop.product("Pen", 333)
        val till = shop.till().loadPrices()
        val memberId = till.join()
        val sale = till.sale(pen to 3, memberId = memberId)
        till.hand(sale)
        assertThat(till.points()).isEqualTo(9)

        repeat(3) { till.hand(till.refund(sale, 1 to 1, refundedBefore = it)) }

        assertThat(till.points()).describedAs("in small pieces too, nothing is left").isZero()
    }

    @Test
    fun `whoever wants to be forgotten is`() {
        with(joined()) {
            val found = shop.owner.post("/members/lookup", mapOf("phone" to phone))["memberId"].asString()
            assertThat(shop.manager().delete("/members/$found").status).isEqualTo(403)
            assertThat(shop.owner.delete("/members/$found").status).isEqualTo(204)

            assertThat(till.api.post("/members/lookup", mapOf("phone" to phone)).status).isEqualTo(404)
            assertThat(till.api.post("/members", mapOf("phone" to phone, "name" to "Mia")).status)
                .describedAs("may start again, from zero").isEqualTo(201)
        }
    }
}
