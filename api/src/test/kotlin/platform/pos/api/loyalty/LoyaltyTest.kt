package platform.pos.api.loyalty

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestTill

class LoyaltyTest : ApiTest() {
    private val phone = "+12125550123"

    private fun TestTill.join() = api.post("/members", mapOf("phone" to phone, "name" to "Mia"))["memberId"].asString()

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
}
