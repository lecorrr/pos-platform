package platform.pos.api.access

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.Shop.Companion.PASSWORD
import platform.pos.api.TestClock
import java.net.URI
import java.time.Duration

@ResourceLock("clock")
class OfficeAccessTest : ApiTest() {
    @Test
    fun `a new owner chooses a password and signs in`() {
        val shop = Shop(http)

        val me = shop.owner.get("/session")

        assertThat(me.status).isEqualTo(200)
        assertThat(me["role"].asString()).isEqualTo("OWNER")
        assertThat(me["merchantName"].asString()).isEqualTo("Hudson Outfitters")
        assertThat(me["email"].asString()).isEqualTo(shop.ownerEmail)
    }

    @Test
    fun `the session cookie is out of reach of scripts and of other sites`() {
        val shop = Shop(http)
        val browser = http.Browser().also { it.get("/session") }

        val answer = browser.post("/session", mapOf("email" to shop.ownerEmail, "password" to PASSWORD))

        val cookie = answer.headers.getValue("set-cookie").single { it.startsWith("SESSION=") }
        assertThat(cookie).contains("HttpOnly").contains("SameSite=Strict")
    }

    @Test
    fun `a wrong password and an unknown address get the same answer`() {
        val shop = Shop(http)
        val browser = http.Browser("198.51.100.20").also { it.get("/session") }

        val wrong = browser.post("/session", mapOf("email" to shop.ownerEmail, "password" to "eight green umbrellas"))
        val unknown = browser.post("/session", mapOf("email" to "nobody@example.com", "password" to PASSWORD))

        assertThat(wrong.status).isEqualTo(401)
        assertThat(wrong.body).isEqualTo(unknown.body)
    }

    @Test
    fun `guessing is slowed down, and only for the one who guesses`() {
        val shop = Shop(http)
        val guesser = http.Browser("203.0.113.5").also { it.get("/session") }
        val guess = mapOf("email" to shop.ownerEmail, "password" to "wrong wrong wrong")

        repeat(10) { assertThat(guesser.post("/session", guess).status).isEqualTo(401) }

        assertThat(guesser.post("/session", guess).code).isEqualTo("too-many-attempts")
        // Even the right password does not help from there. The owner at home is not affected.
        assertThat(
            guesser.post("/session", mapOf("email" to shop.ownerEmail, "password" to PASSWORD)).status,
        ).isEqualTo(429)
        val home = http.Browser("198.51.100.30").also { it.get("/session") }
        assertThat(
            home.post("/session", mapOf("email" to shop.ownerEmail, "password" to PASSWORD)).status,
        ).isEqualTo(200)
        // An invented address on the left of the header changes nothing.
        val disguised = http.Browser("192.0.2.1, 203.0.113.5").also { it.get("/session") }
        assertThat(disguised.post("/session", guess).status).isEqualTo(429)
        TestClock.later(Duration.ofMinutes(15)) { assertThat(guesser.post("/session", guess).status).isEqualTo(401) }
    }

    @Test
    fun `a request without the token from the cookie is refused`() {
        val shop = Shop(http)

        assertThat(shop.owner.send("DELETE", "/session", null, csrf = null).status).isEqualTo(403)
        assertThat(shop.owner.get("/session").status).isEqualTo(200)
    }

    @Test
    fun `signing out ends the session on the server`() {
        val shop = Shop(http)
        val copy = http.Browser().also { it.cookies.cookieStore.add(URI("http://localhost"), sessionCookie(shop)) }
        assertThat(copy.get("/session").status).isEqualTo(200)

        assertThat(shop.owner.delete("/session").status).isEqualTo(204)

        assertThat(copy.get("/session").status).isEqualTo(401)
    }

    @ParameterizedTest
    @ValueSource(strings = [NUL_IN_BASE64, "00000000-0000-0000-0000-000000000000", "%", "x"])
    fun `a made-up cookie is no session`(cookie: String) {
        val answer = http.send("GET", "/api/office/v1/session", mapOf("Cookie" to "SESSION=$cookie"))

        assertThat(answer.status).isEqualTo(401)
    }

    @Test
    fun `a session ends after twelve hours, however busy it was`() {
        val shop = Shop(http)

        TestClock.later(Duration.ofHours(11)) { assertThat(shop.owner.get("/session").status).isEqualTo(200) }
        TestClock.later(Duration.ofHours(13)) { assertThat(shop.owner.get("/session").status).isEqualTo(401) }
    }

    @Test
    fun `sessions that are over are deleted`(
        @Autowired database: JdbcClient,
        @Autowired cleanup: ExpiredSessionCleanup,
    ) {
        val over = Shop(http).owner.sessionId
        val alive = Shop(http).owner.sessionId
        database.sql("UPDATE spring_session SET expiry_time = 1 WHERE session_id = ?").param(over).update()

        cleanup.run()

        val left = database.sql("SELECT session_id FROM spring_session WHERE session_id IN (?, ?)")
        assertThat(left.params(over, alive).query(String::class.java).list()).containsExactly(alive)
    }

    /** Another one would not know that a busy database is no error, see SchedulingConfig. */
    @Test
    fun `everything in the background has the same scheduler`() {
        val threads = Thread.getAllStackTraces().keys.map(Thread::getName)
        assertThat(threads).anyMatch { it.startsWith("scheduling-") }.noneMatch { it.startsWith("spring-session-") }
    }

    @Test
    fun `an invitation works once and expires after three days`() {
        val shop = Shop(http)
        val invite = { mail: String ->
            shop.owner.post("/users", mapOf("email" to mail, "name" to "Max", "role" to "MANAGER"))["token"].asString()
        }
        val browser = http.Browser().also { it.get("/session") }
        val used = invite("used-${shop.merchantId}@example.com")
        val late = invite("late-${shop.merchantId}@example.com")

        assertThat(browser.get("/invitations/$used")["merchantName"].asString()).isEqualTo("Hudson Outfitters")
        assertThat(browser.post("/invitations/$used", mapOf("password" to PASSWORD)).status).isEqualTo(204)
        assertThat(browser.post("/invitations/$used", mapOf("password" to PASSWORD)).status).isEqualTo(404)
        TestClock.later(Duration.ofDays(4)) { assertThat(browser.get("/invitations/$late").status).isEqualTo(404) }
    }

    @ParameterizedTest
    @ValueSource(
        strings = ["short one", "my password is long", "aaaaaaaaaaaaaaaaaa", "123456789123456789", "1q2w3e4r1q2w3e4r"],
    )
    fun `a password that is guessed first is refused`(password: String) {
        val shop = Shop(http)
        val request = mapOf("email" to "p-${shop.merchantId}@example.com", "name" to "Max", "role" to "MANAGER")
        val token = shop.owner.post("/users", request)["token"].asString()

        val answer = shop.owner.post("/invitations/$token", mapOf("password" to password))

        assertThat(answer.status).isEqualTo(400)
        assertThat(answer["detail"].asString()).startsWith("password")
        assertThat(
            shop.owner.get("/invitations/$token").status,
        ).describedAs("the invitation is still good").isEqualTo(200)
    }

    @Test
    fun `a new password ends the sessions of the old one`() {
        val shop = Shop(http)
        val token =
            shop.owner
                .post(
                    "/users",
                    mapOf("email" to shop.ownerEmail, "name" to "Olga", "role" to "OWNER"),
                )["token"]
                .asString()

        val browser = http.Browser().also { it.get("/session") }
        assertThat(
            browser.post("/invitations/$token", mapOf("password" to "nine green umbrellas")).status,
        ).isEqualTo(204)

        assertThat(shop.owner.get("/session").status).isEqualTo(401)
    }

    @Test
    fun `a removed user is out at once`() {
        val shop = Shop(http)
        val manager = shop.manager()
        val users = shop.owner.get("/users").body
        val managerId = users.first { it["role"].asString() == "MANAGER" }["userId"].asString()

        assertThat(shop.owner.delete("/users/$managerId").status).isEqualTo(204)

        assertThat(manager.get("/session").status).isEqualTo(401)
        assertThat(shop.owner.get("/users").body).hasSize(1)
    }

    @Test
    fun `owners cannot remove themselves`() {
        val shop = Shop(http)
        val ownId = shop.owner.get("/session")["userId"].asString()

        assertThat(shop.owner.delete("/users/$ownId").code).isEqualTo("own-account")
    }

    private fun sessionCookie(shop: Shop) = shop.owner.cookies.cookieStore.cookies
        .single { it.name == "SESSION" }

    private companion object {
        /** PostgreSQL has no place for this character in a text, and refuses to look for one. */
        const val NUL_IN_BASE64 = "AA=="
    }
}
