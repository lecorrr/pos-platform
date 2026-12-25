package platform.pos.api.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop

class CatalogTest : ApiTest() {
    @Test
    fun `taxes are set for a store as a whole`() {
        val shop = Shop(http).apply { taxes() }
        val path = "/stores/${shop.storeId}/taxes"
        val before = shop.owner.get(path)
        assertThat(before["categories"].values().map { it["name"].asString() }).containsExactly("general", "groceries")
        assertThat(before["categories"][0]["rates"]).hasSize(2)

        assertThat(shop.owner.put(path, before.body)["changed"].asInt()).describedAs("nothing new").isZero()
        shop.taxes("New York State" to 40_000, "New York City" to 45_000, "Transit district" to 3_750)

        val rates = shop.owner.get(path)["categories"][0]["rates"].values()
        assertThat(rates.associate { it["jurisdiction"].asString() to it["rateMillionths"].asInt() })
            .isEqualTo(mapOf("New York State" to 40_000, "New York City" to 45_000, "Transit district" to 3_750))
    }
}
