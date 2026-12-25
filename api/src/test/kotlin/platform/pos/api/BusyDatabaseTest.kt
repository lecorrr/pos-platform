package platform.pos.api

import com.zaxxer.hikari.HikariDataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalStateException
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.parallel.Isolated
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.transaction.CannotCreateTransactionException
import platform.pos.api.access.SignInRateLimiter
import platform.pos.api.platform.ProblemFilter
import platform.pos.schema.TestDatabase
import platform.pos.schema.update
import java.sql.Connection
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.supplyAsync

/** What people hear while other requests have every connection to the database. */
@Isolated("It takes them all")
@ExtendWith(OutputCaptureExtension::class)
class BusyDatabaseTest : ApiTest() {
    @Autowired
    private lateinit var pool: HikariDataSource

    private inner class Crowd : AutoCloseable {
        private val taken = mutableListOf<Connection>()

        fun takeAllConnections() = repeat(pool.maximumPoolSize) { taken += pool.connection }

        override fun close() = taken.forEach(Connection::close)
    }

    @Test
    fun `whoever needs the database is asked to try again, and nobody else`(output: CapturedOutput) {
        val shop = Shop(http)
        val till = shop.till()
        val madeUp = mapOf("Cookie" to "SESSION=00000000-0000-0000-0000-000000000000")
        // Each of them waits three seconds for a connection, so they ask side by side.
        val (needy, strangers) = Crowd().use { crowd ->
            crowd.takeAllConnections()
            val needy = listOf<() -> TestHttp.Answer>(
                { till.api.get("/state") },
                { shop.owner.get("/stores") },
                { http.send("GET", "/api/office/v1/stores", madeUp) },
            ).map { supplyAsync(it) }
            val strangers = listOf("/api/office/v1/stores", "/api/register/v1/state", "/api/nowhere").map {
                supplyAsync { http.send("GET", it) }
            }
            needy.map { it.join() } to strangers.map { it.join() }
        }

        assertThat(needy).allSatisfy {
            assertThat(it.status).isEqualTo(503)
            assertThat(it.code).isEqualTo("try-again")
        }
        assertThat(strangers).allSatisfy { assertThat(it.status).isEqualTo(401) }
        assertThat(output.lines().filter { "\"level\":\"ERROR\"" in it }).describedAs("errors in the log").isEmpty()
    }

    /** Lets no statement get past the locks of this connection, until the answer is there. */
    private fun Connection.cancelWhoeverWaits(answer: CompletableFuture<TestHttp.Answer>): TestHttp.Answer {
        await().until {
            update(
                """
                SELECT pg_cancel_backend(pid) FROM pg_locks
                WHERE NOT granted AND pg_backend_pid() = ANY (pg_blocking_pids(pid))
                """.trimIndent(),
            )
            answer.isDone
        }
        return answer.join()
    }

    @Test
    fun `whoever is asked to try again can do that, because nothing was done`() {
        val shop = Shop(http)
        val store = mapOf(
            "name" to "Hoboken",
            "address" to "1 Main St, Hoboken, NJ 07030",
            "timeZone" to "America/New_York",
            "cashRounding" to "NONE",
        )

        val answer = TestDatabase.app.connection.use { other ->
            other.autoCommit = false
            // The session cannot note any more when it was last used.
            other.update("SELECT FROM spring_session WHERE session_id = ? FOR UPDATE", shop.owner.sessionId)
            other.cancelWhoeverWaits(supplyAsync { shop.owner.post("/stores", store) })
        }

        assertThat(answer.status).isEqualTo(503)
        assertThat(shop.owner.get("/stores").body.toList().map { it["name"].asString() }).containsExactly("Brooklyn")
    }

    @Test
    fun `a code that brought a till no token is still good`() {
        val shop = Shop(http)
        val code = shop.owner.post("/registers", mapOf("storeId" to shop.storeId, "name" to "Front"))["code"].asString()
        val enrol = { http.Till(null).post("/enrolment", mapOf("code" to code)) }

        val refused = TestDatabase.app.connection.use { other ->
            other.autoCommit = false
            other.update("LOCK TABLE register_tokens IN EXCLUSIVE MODE")
            other.cancelWhoeverWaits(supplyAsync(enrol))
        }

        assertThat(refused.status).isEqualTo(503)
        assertThat(enrol().status).isEqualTo(201)
    }

    @Test
    fun `a new password ends the sessions of the old one, or nothing is done at all`() {
        val shop = Shop(http)
        val owner = mapOf("email" to shop.ownerEmail, "name" to "Olga", "role" to "OWNER")
        val token = shop.owner.post("/users", owner)["token"].asString()
        val browser = http.Browser().also { it.get("/session") }
        val accept = { browser.post("/invitations/$token", mapOf("password" to "nine green umbrellas")) }

        val refused = TestDatabase.app.connection.use { other ->
            other.autoCommit = false
            other.update("SELECT FROM spring_session WHERE session_id = ? FOR UPDATE", shop.owner.sessionId)
            other.cancelWhoeverWaits(supplyAsync(accept))
        }

        assertThat(refused.status).isEqualTo(503)
        assertThat(accept().status).describedAs("the invitation is still good").isEqualTo(204)
        assertThat(shop.owner.get("/session").status).isEqualTo(401)
    }

    @Test
    fun `whoever knows the password gets in, even if the attempt stays counted`(@Autowired limiter: SignInRateLimiter) {
        val who = Crowd().use { crowd ->
            limiter.attempt("olga@example.com", "203.0.113.12") {
                crowd.takeAllConnections()
                "Olga"
            }
        }

        assertThat(who).isEqualTo("Olga")
    }

    @Test
    fun `an answer that is not out yet turns into the request to try again`(@Autowired filter: ProblemFilter) {
        val response = MockHttpServletResponse()

        filter.doFilter(MockHttpServletRequest(), response) { _, unfinished ->
            unfinished.outputStream.print("half an ans")
            throw busy
        }

        assertThat(response.status).isEqualTo(503)
        assertThat(TestHttp.json.readTree(response.contentAsString)["code"].asString()).isEqualTo("try-again")
    }

    /** What still fails then is only the last look of Spring Session at the session. */
    @Test
    fun `an answer that is out stays as it is`(@Autowired filter: ProblemFilter) {
        val response = MockHttpServletResponse()

        filter.doFilter(MockHttpServletRequest(), response) { _, finished ->
            finished.outputStream.print("the answer")
            finished.flushBuffer()
            throw busy
        }

        assertThat(response.status).isEqualTo(200)
        assertThat(response.contentAsString).isEqualTo("the answer")
    }

    @Test
    fun `a bug in a filter is no busy database`(@Autowired filter: ProblemFilter) {
        assertThatIllegalStateException().isThrownBy {
            filter.doFilter(MockHttpServletRequest(), MockHttpServletResponse()) { _, _ -> error("a bug") }
        }
    }

    private companion object {
        val busy = CannotCreateTransactionException("Could not open JDBC Connection for transaction")
    }
}
