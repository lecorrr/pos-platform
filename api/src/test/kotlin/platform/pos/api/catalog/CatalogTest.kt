package platform.pos.api.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestHttp
import java.util.concurrent.Executors

class CatalogTest : ApiTest() {
    private fun product(sku: String, price: Int = 1000, name: String = "Mug $sku", barcode: String? = null) =
        mapOf("sku" to sku, "name" to name, "taxCategory" to "general", "priceCents" to price, "barcode" to barcode)
            .filterValues { it != null }

    private fun Shop.save(vararg products: Map<String, Any?>): TestHttp.Answer =
        owner.put("/products", mapOf("products" to products.toList()))

    @Test
    fun `saving is one version for all of it, and saving the same again is none`() {
        val shop = Shop(http)

        val first = shop.save(product("A"), product("B"))
        val again = shop.save(product("A"), product("B"))
        val changed = shop.save(product("A", price = 900), product("B"))

        assertThat(first["changed"].asInt()).isEqualTo(2)
        assertThat(again["changed"].asInt()).isZero()
        assertThat(again["version"].asLong()).isEqualTo(first["version"].asLong())
        assertThat(changed["changed"].asInt()).isEqualTo(1)
        assertThat(changed["version"].asLong()).isEqualTo(first["version"].asLong() + 1)
    }

    @Test
    fun `a product keeps its id when its price or its name changes`() {
        val shop = Shop(http)
        shop.save(product("A"))
        val before = shop.owner.get("/products")["items"].single()

        shop.save(product("A", price = 900, name = "Cup"))

        val after = shop.owner.get("/products")["items"].single()
        assertThat(after["productId"]).isEqualTo(before["productId"])
        assertThat(after["priceCents"].asInt()).isEqualTo(900)
        assertThat(after["name"].asString()).isEqualTo("Cup")
    }

    @Test
    fun `a barcode belongs to one product, and can move to another in one step`() {
        val shop = Shop(http)
        shop.save(product("A", barcode = "4006381333931"))

        assertThat(shop.save(product("B", barcode = "4006381333931")).code).isEqualTo("barcode-in-use")
        assertThat(shop.save(product("A"), product("B", barcode = "4006381333931")).status).isEqualTo(200)
    }

    @Test
    fun `a list that contradicts itself is refused`() {
        val shop = Shop(http)

        assertThat(shop.save(product("A"), product("A", price = 5)).status).isEqualTo(400)
        assertThat(shop.save(product("A", price = -1)).status).isEqualTo(400)
        assertThat(shop.save(product("no spaces please")).status).isEqualTo(400)
        assertThat(shop.owner.get("/products")["items"]).isEmpty()
    }

    @Test
    fun `whoever breaks the contract hears what is wrong`() {
        val shop = Shop(http)

        val parameter = shop.owner.get("/products?limit=100000")
        val field = shop.save(product("A", price = -1))
        val shape = shop.owner.post("/promotions", listOf("not", "an", "object"))

        assertThat(listOf(parameter, field, shape)).allMatch { it.status == 400 && it.code == "bad-request" }
        assertThat(parameter["detail"].asString()).contains("limit")
        assertThat(field["detail"].asString()).contains("priceCents")
    }

    @Test
    fun `the list is searched and paged without losing or repeating anything`() {
        val shop = Shop(http)
        // Several share a name, so the name alone does not say where a page ends.
        shop.save(*Array(23) { product("SKU-$it", name = "Mug ${it / 5}") }, product("CUP", name = "100% cotton cup"))

        val seen = shop.owner.everyPage("/products?search=mug&limit=7").map { it["sku"].asString() }

        assertThat(seen).hasSize(23).doesNotHaveDuplicates()
        assertThat(shop.owner.get("/products?search=100%25")["items"].single()["sku"].asString()).isEqualTo("CUP")
        assertThat(shop.owner.get("/products?search=%25%25")["items"]).describedAs("no wildcards").isEmpty()
    }

    /** The name is a part of what says where the next page starts. */
    @ParameterizedTest
    @ValueSource(strings = ["w", "€", "two\nlines "])
    fun `a page can end at the longest name`(text: String) {
        val shop = Shop(http)
        val name = text.repeat(200).take(200)
        shop.save(*Array(3) { product("SKU-$it", name = name) })

        val seen = shop.owner.everyPage("/products?limit=1").map { it["sku"].asString() }

        assertThat(seen).containsExactlyInAnyOrder("SKU-0", "SKU-1", "SKU-2")
    }

    @Test
    fun `a retired product disappears together with its promotions`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val sale = mapOf("productId" to mug, "name" to "Half", "kind" to "PERCENT_OFF", "rateMillionths" to 500_000)
        assertThat(shop.owner.post("/promotions", sale).status).isEqualTo(201)

        assertThat(shop.owner.delete("/products/$mug")["changed"].asInt()).isEqualTo(2)

        assertThat(shop.owner.get("/products")["items"]).isEmpty()
        assertThat(shop.owner.get("/promotions").body).isEmpty()
        assertThat(shop.owner.delete("/products/$mug").status).isEqualTo(404)
        assertThat(shop.owner.post("/promotions", sale).status).isEqualTo(404)
    }

    @Test
    fun `a promotion ends`() {
        val shop = Shop(http).apply { taxes() }
        val mug = shop.product("Mug", 1000)
        val threeForTwo = mapOf(
            "productId" to mug,
            "name" to "3 for $20",
            "kind" to "MULTI_BUY",
            "groupSize" to 3,
            "groupPriceCents" to 2000,
        )
        val promotion = shop.owner.post("/promotions", threeForTwo)["promotionId"].asString()
        // A product with a new price is still the same product.
        shop.product("Mug", 1200)
        val running = shop.owner.get("/promotions").body.single()
        assertThat(running["name"].asString()).isEqualTo("3 for $20")
        assertThat(running["productName"].asString()).isEqualTo("Mug")

        assertThat(shop.owner.delete("/promotions/$promotion").status).isEqualTo(200)

        assertThat(shop.owner.get("/promotions").body).isEmpty()
        assertThat(shop.owner.delete("/promotions/$promotion").status).isEqualTo(404)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            """{"kind":"PERCENT_OFF"}""",
            """{"kind":"PERCENT_OFF","rateMillionths":100000,"groupSize":3}""",
            """{"kind":"PERCENT_OFF","rateMillionths":1000001}""",
            """{"kind":"MULTI_BUY","groupSize":3}""",
            """{"kind":"MULTI_BUY","groupSize":1,"groupPriceCents":100}""",
            """{"kind":"MULTI_BUY","groupSize":3,"groupPriceCents":100,"rateMillionths":1}""",
        ],
    )
    fun `a promotion has the fields of its kind`(fields: String) {
        val shop = Shop(http)
        val mug = shop.product("Mug", 1000)
        val request = """{"productId":"$mug","name":"Odd",${fields.removePrefix("{")}"""

        assertThat(shop.owner.post("/promotions", request).status).isEqualTo(400)
    }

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

    @Test
    fun `changes at the same moment get versions one after the other`() {
        val shop = Shop(http)

        val versions = Executors.newCachedThreadPool().use { threads ->
            List(8) { index ->
                threads.submit<Long> { shop.save(product("SKU-$index"))["version"].asLong() }
            }.map { it.get() }
        }

        assertThat(versions.sorted()).isEqualTo((versions.min()..versions.min() + 7).toList())
        assertThat(shop.owner.get("/products")["items"]).hasSize(8)
    }
}
