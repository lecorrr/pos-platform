package platform.pos.api

import platform.pos.schema.NewMerchant
import platform.pos.schema.TestDatabase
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

    fun till(storeId: String = this.storeId): TestTill {
        val name = "Till ${UUID.randomUUID()}"
        val code = owner.post("/registers", mapOf("storeId" to storeId, "name" to name))["code"].asString()
        val enrolment = http.Till(null).post("/enrolment", mapOf("code" to code))
        val registerId = enrolment["state"]["registerId"].asString()
        return TestTill(http.Till(enrolment["token"].asString()), registerId)
    }

    companion object {
        const val PASSWORD = "seven green umbrellas"
    }
}
