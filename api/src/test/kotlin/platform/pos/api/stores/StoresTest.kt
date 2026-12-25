package platform.pos.api.stores

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestClock
import java.time.Duration

@ResourceLock("clock")
class StoresTest : ApiTest() {
    @Test
    fun `a till trades its code for a token and learns about its store`() {
        val shop = Shop(http, cashRounding = "NEAREST_NICKEL")
        val code = shop.owner.post("/registers", mapOf("storeId" to shop.storeId, "name" to "Front"))["code"].asString()

        val enrolment = http.Till(null).post("/enrolment", mapOf("code" to code))

        assertThat(enrolment.status).isEqualTo(201)
        val state = http.Till(enrolment["token"].asString()).get("/state")
        assertThat(state["merchantId"].asString()).isEqualTo("${shop.merchantId}")
        assertThat(state["registerName"].asString()).isEqualTo("Front")
        assertThat(state["store"]["cashRounding"].asString()).isEqualTo("NEAREST_NICKEL")
        assertThat(state["receiptsAddress"].asString()).isEqualTo("$RECEIPTS_ADDRESS/${shop.merchantId}")
        val register = shop.owner.get("/registers").body.single()
        assertThat(register["enrolled"].asBoolean()).isTrue()
        assertThat(register["lastSeenAt"].asString()).describedAs("online").isNotEmpty()
    }

    @Test
    fun `a code works once and for half an hour`() {
        val shop = Shop(http)
        val enrol = { code: String -> http.Till(null).post("/enrolment", mapOf("code" to code)).status }
        val used = shop.owner.post("/registers", mapOf("storeId" to shop.storeId, "name" to "Front"))["code"].asString()
        val late = shop.owner.post("/registers", mapOf("storeId" to shop.storeId, "name" to "Back"))["code"].asString()

        assertThat(enrol(used)).isEqualTo(201)
        assertThat(enrol(used)).isEqualTo(404)
        TestClock.later(Duration.ofMinutes(31)) { assertThat(enrol(late)).isEqualTo(404) }
        assertThat(enrol("AAAA-BBBB-CCCC")).isEqualTo(404)
    }

    @Test
    fun `names are unique where people pick by name`() {
        val shop = Shop(http)
        val store = mapOf(
            "name" to "Brooklyn",
            "address" to "1",
            "timeZone" to "America/New_York",
            "cashRounding" to "NONE",
        )
        val register = mapOf("storeId" to shop.storeId, "name" to "Front")
        shop.owner.post("/registers", register)

        assertThat(shop.owner.post("/stores", store).code).isEqualTo("name-in-use")
        assertThat(shop.owner.post("/registers", register).code).isEqualTo("name-in-use")
        assertThat(Shop(http).owner.get("/stores").body).describedAs("another merchant may use it").hasSize(1)
    }

    @Test
    fun `a time zone has to exist`() {
        val store = mapOf("name" to "Mars", "address" to "1", "timeZone" to "Mars/Base", "cashRounding" to "NONE")

        val answer = Shop(http).owner.post("/stores", store)

        assertThat(answer.status).isEqualTo(400)
        assertThat(answer["detail"].asString()).contains("Mars/Base")
    }
}
