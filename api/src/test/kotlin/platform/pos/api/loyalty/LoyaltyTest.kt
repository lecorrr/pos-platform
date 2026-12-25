package platform.pos.api.loyalty

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestTill
import java.util.UUID
import java.util.concurrent.Executors

class LoyaltyTest : ApiTest() {
    private val phone = "+12125550123"

    private fun TestTill.join() = api.post("/members", mapOf("phone" to phone, "name" to "Mia"))["memberId"].asString()

    private fun TestTill.points() = api.post("/members/lookup", mapOf("phone" to phone))["points"].asLong()

    private fun TestTill.redeem(id: String, memberId: String, points: Long) =
        api.put("/redemptions/$id", mapOf("memberId" to memberId, "points" to points))

    private fun cancelled(till: TestTill, id: String, memberId: String, points: Long) =
        till.entry("REDEMPTION_CANCELLED", mapOf("redemptionId" to id, "memberId" to memberId, "points" to points))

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
    fun `points set aside are spent by the sale`() {
        with(joined()) {
            val redemption = "${UUID.randomUUID()}"
            val held = till.redeem(redemption, memberId, 80)
            assertThat(held.status).isEqualTo(200)
            assertThat(held["pointsLeft"].asLong()).isEqualTo(20)
            assertThat(
                till.redeem(redemption, memberId, 80)["pointsLeft"].asLong(),
            ).describedAs("repeated").isEqualTo(20)

            till.hand(till.sale(chair to 1, rewardCents = 80, memberId = memberId, redemptionId = redemption))

            assertThat(shop.discrepancies()).isEmpty()
            // 20 left, and 99 for the 99.20 dollars that were paid.
            assertThat(till.points()).isEqualTo(20 + 99)
        }
    }

    @Test
    fun `points the sale did not need come back`() {
        with(joined()) {
            val pen = shop.product("Pen", 30)
            till.loadPrices()
            val redemption = "${UUID.randomUUID()}"
            till.redeem(redemption, memberId, 80)

            till.hand(till.sale(pen to 1, rewardCents = 80, memberId = memberId, redemptionId = redemption))

            assertThat(till.points()).isEqualTo(70)
        }
    }

    @Test
    fun `a cancelled redemption gives the points back, once`() {
        with(joined()) {
            val redemption = "${UUID.randomUUID()}"
            till.redeem(redemption, memberId, 80)

            till.hand(cancelled(till, redemption, memberId, 80), cancelled(till, redemption, memberId, 80))

            assertThat(till.points()).isEqualTo(100)
            assertThat(till.redeem(redemption, memberId, 80).code).isEqualTo("redemption-differs")
        }
    }

    @Test
    fun `a request that was given up is refused when it arrives after all`() {
        with(joined()) {
            val redemption = "${UUID.randomUUID()}"

            till.hand(cancelled(till, redemption, memberId, 80))

            assertThat(till.redeem(redemption, memberId, 80).code).isEqualTo("redemption-differs")
            assertThat(till.points()).isEqualTo(100)
        }
    }

    @Test
    fun `two tills cannot spend the same points`() {
        with(joined()) {
            val tills = List(4) { shop.till() }

            val answers = Executors.newCachedThreadPool().use { threads ->
                List(16) { threads.submit<Int> { tills[it % 4].redeem("${UUID.randomUUID()}", memberId, 60).status } }
                    .map { it.get() }
            }

            assertThat(answers.count { it == 200 }).isEqualTo(1)
            assertThat(answers.count { it == 409 }).isEqualTo(15)
            assertThat(till.points()).isEqualTo(40)
        }
    }

    @Test
    fun `a reward without points is stored and reported`() {
        with(joined()) {
            till.hand(till.sale(chair to 1, rewardCents = 500, memberId = memberId))

            val found = shop.discrepancies().single()
            assertThat(found["kind"].asString()).isEqualTo("REWARD_WITHOUT_POINTS")
            assertThat(found["actualCents"].asLong()).isEqualTo(500)
        }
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
