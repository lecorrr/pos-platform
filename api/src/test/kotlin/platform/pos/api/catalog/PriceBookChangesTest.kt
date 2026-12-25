package platform.pos.api.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.schema.TestDatabase
import platform.pos.schema.update

class PriceBookChangesTest : ApiTest() {
    @Test
    fun `a new till gets everything, and then only what changed`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val cup = shop.product("Cup", 700)
        val till = shop.till().api

        val all = till.get("/price-book?since=0")
        assertThat(all["complete"].asBoolean()).isTrue()
        assertThat(all["products"]).hasSize(2)
        val taxes = all["taxCategories"].values().associate { it["name"].asString() to it["rateMillionths"].asInt() }
        assertThat(taxes).isEqualTo(mapOf("general" to 88_750, "groceries" to 0))

        shop.product("Cup", 800)
        shop.owner.delete("/products/$mug")
        val changes = till.get("/price-book?since=${all["version"]}")

        assertThat(changes["complete"].asBoolean()).isFalse()
        assertThat(changes["products"].single()["priceCents"].asInt()).isEqualTo(800)
        assertThat(changes["products"].single()["productId"].asString()).isEqualTo(cup)
        assertThat(changes["retiredProductIds"].single().asString()).isEqualTo(mug)

        val nothing = till.get("/price-book?since=${changes["version"]}")
        assertThat(nothing["version"]).isEqualTo(changes["version"])
        assertThat(nothing["products"]).isEmpty()
        assertThat(nothing["taxCategories"]).isEmpty()
    }

    @Test
    fun `promotions come and go`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val till = shop.till().api
        val start = till.get("/price-book?since=0")["version"]
        val half = mapOf("productId" to mug, "name" to "Half", "kind" to "PERCENT_OFF", "rateMillionths" to 500_000)
        val promotion = shop.owner.post("/promotions", half)["promotionId"].asString()

        val started = till.get("/price-book?since=$start")
        shop.owner.delete("/promotions/$promotion")
        val ended = till.get("/price-book?since=${started["version"]}")

        assertThat(started["promotions"].single()["promotionId"].asString()).isEqualTo(promotion)
        assertThat(started["promotions"].single()["rateMillionths"].asInt()).isEqualTo(500_000)
        assertThat(started["products"]).describedAs("the product itself did not change").isEmpty()
        assertThat(ended["retiredPromotionIds"].single().asString()).isEqualTo(promotion)
    }

    @Test
    fun `a till never gets the prices of one version under the number of another`() {
        val shop = Shop(http).apply { taxes() }
        shop.product("Mug", 1000)
        val till = shop.till().api
        val start = till.get("/price-book?since=0")["version"].asLong()

        // Each change is a version, so the price says which one it belongs to.
        val owner = Thread.ofVirtual().start { for (change in 1..150L) shop.product("Mug", 1000 + change) }
        val seen = mutableListOf<Pair<Long, Long>>()
        while (owner.isAlive) {
            val book = till.get("/price-book?since=0")
            seen += book["version"].asLong() - start to book["products"].single()["priceCents"].asLong() - 1000
        }

        assertThat(seen).hasSizeGreaterThan(50).allMatch { (version, price) -> version == price }
    }

    @Test
    fun `a till that knows more than the restored server starts over`() {
        val shop = Shop(http).apply { taxes() }
        shop.product("Mug", 1000)
        val till = shop.till().api
        val version = till.get("/price-book?since=0")["version"].asLong()

        // The version of the till was lost with the database.
        val ahead = till.get("/price-book?since=${version + 3}")
        assertThat(ahead["complete"].asBoolean()).isTrue()
        assertThat(ahead["version"].asLong()).isEqualTo(version)
        assertThat(ahead["products"]).hasSize(1)

        // Later the server has versions with the same numbers again. After a restore it is told not to trust them.
        TestDatabase.asMerchant(shop.merchantId) {
            it.update(
                "UPDATE merchants SET price_book_version = ?, price_book_complete_before = ?",
                version + 1000,
                version + 1000,
            )
        }
        val after = till.get("/price-book?since=${version + 3}")
        assertThat(after["complete"].asBoolean()).isTrue()
        assertThat(after["version"].asLong()).isEqualTo(version + 1000)
        assertThat(till.get("/price-book?since=${version + 1000}")["complete"].asBoolean()).isFalse()
    }
}
