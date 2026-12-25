package platform.pos.api.stores

import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.TestClock
import platform.pos.schema.TestDatabase
import platform.pos.schema.column
import platform.pos.schema.update
import java.time.Duration
import java.util.concurrent.CompletableFuture.supplyAsync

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
    fun `a replaced till locks out the old one and goes on with its journal`() {
        val shop = Shop(http)
        val old = shop.till()
        old.hand(old.openShift(), old.moveCash(100))

        val code = shop.owner.post("/registers/${old.registerId}/enrolment-code")["code"].asString()
        val enrolment = http.Till(null).post("/enrolment", mapOf("code" to code))

        assertThat(enrolment["state"]["registerId"].asString()).isEqualTo(old.registerId)
        assertThat(enrolment["state"]["lastSeq"].asLong()).isEqualTo(2)
        assertThat(old.api.get("/state").status).isEqualTo(401)
    }

    @Test
    fun `a stolen till is locked out at once, and so is its open code`() {
        val shop = Shop(http)
        val till = shop.till()
        val code = shop.owner.post("/registers/${till.registerId}/enrolment-code")["code"].asString()

        assertThat(shop.owner.delete("/registers/${till.registerId}/token").status).isEqualTo(204)

        assertThat(till.api.get("/state").status).isEqualTo(401)
        assertThat(http.Till(null).post("/enrolment", mapOf("code" to code)).status).isEqualTo(404)
        assertThat(shop.owner.get("/registers").body.single()["enrolled"].asBoolean()).isFalse()
    }

    /** Both need the code and the token. If each had one of the two and waited for the other, one of them would fail. */
    @Test
    fun `a till that enrols and an owner who locks it out do not stop each other`() {
        val shop = Shop(http)
        val till = shop.till()
        shop.owner.post("/registers/${till.registerId}/enrolment-code")

        val lockedOut = TestDatabase.app.connection.use { enrolment ->
            enrolment.autoCommit = false
            enrolment.update("DELETE FROM enrolment_codes WHERE register_id = ?::uuid", till.registerId)
            val answer = supplyAsync { shop.owner.delete("/registers/${till.registerId}/token") }
            await().until {
                enrolment.column(
                    "SELECT pid FROM pg_locks WHERE pg_backend_pid() = ANY (pg_blocking_pids(pid))",
                ).isNotEmpty()
            }
            enrolment.update(
                "UPDATE register_tokens SET issued_at = now() WHERE register_id = ?::uuid",
                till.registerId,
            )
            enrolment.commit()
            answer.join()
        }

        assertThat(lockedOut.status).isEqualTo(204)
        assertThat(till.api.get("/state").status).isEqualTo(401)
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
