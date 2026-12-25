package platform.pos.api.stores

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop

class StoresTest : ApiTest() {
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
