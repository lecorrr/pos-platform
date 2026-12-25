package platform.pos.api

import platform.pos.schema.NewMerchant
import platform.pos.schema.TestDatabase
import java.util.UUID

/** A merchant whose owner signed in, all through the API. */
class Shop(private val http: TestHttp) {
    val ownerEmail = "${UUID.randomUUID()}@example.com"
    private val created = NewMerchant(TestDatabase.owner).create("Hudson Outfitters", "Olga Owner", ownerEmail)
    val merchantId: UUID = created.merchantId
    val owner = signedIn(created.invitationToken, ownerEmail)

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

    companion object {
        const val PASSWORD = "seven green umbrellas"
    }
}
