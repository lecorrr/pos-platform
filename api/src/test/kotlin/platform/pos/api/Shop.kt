package platform.pos.api

import platform.pos.schema.NewMerchant
import platform.pos.schema.TestDatabase
import tools.jackson.databind.JsonNode
import java.util.UUID

/** A merchant whose owner signed in and opened a store, all through the API. */
class Shop(private val http: TestHttp, zone: String = "America/New_York", cashRounding: String = "NONE") {
    val ownerEmail = "${UUID.randomUUID()}@example.com"
    private val created = NewMerchant(TestDatabase.owner).create("Hudson Outfitters", "Olga Owner", ownerEmail)
    val merchantId: UUID = created.merchantId
    val owner = signedIn(created.invitationToken, ownerEmail)
    val storeId: String = owner.post(
        "/stores",
        mapOf(
            "name" to "Brooklyn",
            "address" to "210 Atlantic Ave, Brooklyn, NY 11201",
            "timeZone" to zone,
            "cashRounding" to cashRounding,
        ),
    )["storeId"].asString()

    private fun signedIn(invitationToken: String, email: String): TestHttp.Browser = http.Browser().also {
        it.get("/session")
        check(it.post("/invitations/$invitationToken", mapOf("password" to PASSWORD)).status == 204)
        check(it.post("/session", mapOf("email" to email, "password" to PASSWORD)).status == 200)
    }

    fun manager(): TestHttp.Browser {
        val email = "${UUID.randomUUID()}@example.com"
        val invitation = owner.post("/users", mapOf("email" to email, "name" to "Max", "role" to "MANAGER"))
        return signedIn(invitation["token"].asString(), email)
    }

    /** Sales tax as in New York City: 8.875 percent on most things, nothing on groceries. */
    fun taxes(vararg rates: Pair<String, Int> = arrayOf("New York State" to 40_000, "New York City" to 48_750)) {
        val general = rates.map { (name, rate) -> mapOf("jurisdiction" to name, "rateMillionths" to rate) }
        val categories = listOf(
            mapOf("name" to "general", "rates" to general),
            mapOf("name" to "groceries", "rates" to emptyList<Any>()),
        )
        check(owner.put("/stores/$storeId/taxes", mapOf("categories" to categories)).status == 200)
    }

    fun product(
        name: String,
        priceCents: Long,
        taxCategory: String = "general",
        sku: String = name.replace(' ', '-'),
    ): String {
        val product = mapOf("sku" to sku, "name" to name, "taxCategory" to taxCategory, "priceCents" to priceCents)
        check(owner.put("/products", mapOf("products" to listOf(product))).status == 200)
        return owner.get("/products?search=$sku")["items"].single()["productId"].asString()
    }

    fun till(storeId: String = this.storeId): TestTill {
        val name = "Till ${UUID.randomUUID()}"
        val code = owner.post("/registers", mapOf("storeId" to storeId, "name" to name))["code"].asString()
        val enrolment = http.Till(null).post("/enrolment", mapOf("code" to code))
        val registerId = enrolment["state"]["registerId"].asString()
        return TestTill(http.Till(enrolment["token"].asString()), registerId)
    }

    fun discrepancies(open: Boolean = true): List<JsonNode> =
        owner.get("/discrepancies?limit=200&open=$open")["items"].toList()

    companion object {
        const val PASSWORD = "seven green umbrellas"
    }
}
