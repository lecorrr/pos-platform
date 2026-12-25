package platform.pos.api.access

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatExceptionOfType
import org.assertj.core.api.Assertions.assertThatIllegalStateException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpSession
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME
import org.springframework.session.Session
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.support.TransactionTemplate
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import platform.pos.api.Shop.Companion.PASSWORD
import platform.pos.api.TestClock
import platform.pos.api.platform.ApiProblem
import platform.pos.shared.SecretToken
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.InstantSource
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CompletableFuture.supplyAsync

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

    /** Attempts are counted for each quarter of an hour. Here one has just begun, and does not end during the test. */
    private fun atTheStartOfAQuarter(work: () -> Unit) {
        val quarter = Duration.ofMinutes(15).toMillis()
        TestClock.later(Duration.ofMillis(quarter - TestClock.millis() % quarter), work)
    }

    @Test
    fun `guessing is slowed down, and only for the one who guesses`() = atTheStartOfAQuarter {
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
    fun `guesses at the same moment are counted one by one`() = atTheStartOfAQuarter {
        val shop = Shop(http)
        val guess = mapOf("email" to shop.ownerEmail, "password" to "wrong wrong wrong")
        val guessers = List(30) { http.Browser("203.0.113.6").also { it.get("/session") } }

        val answers = guessers.map { supplyAsync { it.post("/session", guess).status } }.map { it.join() }

        assertThat(answers.groupingBy { it }.eachCount()).isEqualTo(mapOf(401 to 10, 429 to 20))
    }

    /** Too many others were signing in, for instance, or the database was away. */
    @Test
    fun `an attempt whose password nobody looked at does not count`(@Autowired limiter: SignInRateLimiter) =
        atTheStartOfAQuarter {
            val attempt = { check: () -> String? -> limiter.attempt("olga@example.com", "203.0.113.7", check) }

            repeat(11) { assertThatIllegalStateException().isThrownBy { attempt { error("nobody had time") } } }

            assertThat(attempt { "Olga" }).isEqualTo("Olga")
        }

    @Test
    fun `an attempt is taken back from the quarter that it was counted in`(
        @Autowired database: JdbcClient,
        @Autowired transaction: TransactionTemplate,
    ) {
        var now = Instant.now().truncatedTo(ChronoUnit.HOURS).minusSeconds(1)
        val limiter = SignInRateLimiter(database, transaction, InstantSource { now }.withZone(ZoneOffset.UTC))
        val guess = { limiter.attempt("olga@example.com", "203.0.113.9") { null } }

        limiter.attempt("olga@example.com", "203.0.113.9") {
            now = now.plusSeconds(2)
            repeat(10) { guess() }
            "Olga"
        }

        assertThatExceptionOfType(ApiProblem::class.java).isThrownBy { guess() }
    }

    @Test
    fun `whoever is out of attempts for one address uses up none of the network`(
        @Autowired limiter: SignInRateLimiter,
    ) = atTheStartOfAQuarter {
        val guess = { address: String -> limiter.attempt(address, "203.0.113.10") { null } }
        repeat(10) { guess("olga@example.com") }

        repeat(41) {
            assertThatExceptionOfType(ApiProblem::class.java).isThrownBy { guess("olga@example.com") }
        }

        assertThat(List(40) { guess("$it@example.com") }).containsOnlyNulls()
    }

    @Test
    fun `failures are forgotten after a day`(@Autowired limiter: SignInRateLimiter, @Autowired database: JdbcClient) {
        val network = "203.0.113.11"
        val counted = {
            database.sql("SELECT count(*) FROM sign_in_failures WHERE counted_hash = ?")
                .param(SecretToken.hash(network)).query(Int::class.java).single()
        }
        limiter.attempt("olga@example.com", network) { null }

        TestClock.later(Duration.ofHours(23)) { limiter.forget() }
        assertThat(counted()).isEqualTo(1)
        TestClock.later(Duration.ofHours(25)) { limiter.forget() }
        assertThat(counted()).isZero()
    }

    @Test
    fun `a network that is out of attempts leaves nothing more behind`(
        @Autowired limiter: SignInRateLimiter,
        @Autowired database: JdbcClient,
    ) = atTheStartOfAQuarter {
        val guess = { address: String -> limiter.attempt(address, "203.0.113.8") { null } }
        val rows = { database.sql("SELECT count(*) FROM sign_in_failures").query(Int::class.java).single() }
        repeat(50) { guess("$it@example.com") }
        val before = rows()

        assertThatExceptionOfType(ApiProblem::class.java).isThrownBy { guess("one-more@example.com") }

        assertThat(rows()).isEqualTo(before)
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

        chooseNewPassword(shop)

        assertThat(shop.owner.get("/session").status).isEqualTo(401)
    }

    private fun chooseNewPassword(shop: Shop) {
        val owner = mapOf("email" to shop.ownerEmail, "name" to "Olga", "role" to "OWNER")
        val token = shop.owner.post("/users", owner)["token"].asString()
        val browser = http.Browser().also { it.get("/session") }
        val answer = browser.post("/invitations/$token", mapOf("password" to "nine green umbrellas"))
        assertThat(answer.status).isEqualTo(204)
    }

    /** Each part of it is saved by itself, and the database can go away in between. */
    @ParameterizedTest
    @ValueSource(ints = [0, 1, 2])
    fun `half a session is none`(saved: Int, @Autowired sessions: OfficeSessions) {
        val shop = Shop(http)
        val userId = UUID.fromString(shop.owner.get("/session")["userId"].asString())
        val half = object : MockHttpSession() {
            override fun setAttribute(name: String, value: Any?) {
                if (attributeNames.toList().size == saved) throw CannotCreateTransactionException("no connection")
                super.setAttribute(name, value)
            }
        }
        val signIn = object : MockHttpServletRequest() {
            override fun getSession(create: Boolean) = half.takeIf { create }
        }

        assertThatExceptionOfType(CannotCreateTransactionException::class.java)
            .isThrownBy { sessions.start(signIn, Passwords.Account(shop.merchantId, userId, "a hash")) }

        assertThat(sessions.find(MockHttpServletRequest().apply { setSession(half) })).isNull()
    }

    /** During an update both versions run side by side, and each request of a browser may reach the other one. */
    @Test
    fun `a session that began before the update goes on, until there is a new password`(
        @Autowired database: JdbcClient,
    ) {
        val shop = Shop(http)
        val noted = database.sql(
            """
            DELETE FROM spring_session_attributes USING spring_session
            WHERE session_primary_id = primary_id AND session_id = ? AND attribute_name = 'password'
            """,
        )
        assertThat(noted.param(shop.owner.sessionId).update()).isEqualTo(1)

        assertThat(shop.owner.get("/session").status).isEqualTo(200)
        chooseNewPassword(shop)
        assertThat(shop.owner.get("/session").status).isEqualTo(401)
    }

    @Test
    fun `the version before the update can read a session that begins now`(
        @Autowired sessions: FindByIndexNameSessionRepository<out Session>,
    ) {
        val shop = Shop(http)
        val userId = shop.owner.get("/session")["userId"].asString()

        val session = checkNotNull(sessions.findById(shop.owner.sessionId))

        assertThat(session.getAttribute<Any>("merchantId")).isEqualTo("${shop.merchantId}")
        assertThat(session.getAttribute<Any>(PRINCIPAL_NAME_INDEX_NAME)).isEqualTo(userId)
    }

    /** As if the instance had died right after it saved the new password. */
    @Test
    fun `a session is worth nothing without the password it began with`(@Autowired database: JdbcClient) {
        val shop = Shop(http)
        assertThat(shop.owner.get("/session").status).isEqualTo(200)

        database.sql("UPDATE passwords SET password_hash = 'another' WHERE email = ?").param(shop.ownerEmail).update()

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
