package platform.pos.api

import com.zaxxer.hikari.HikariDataSource
import jakarta.servlet.http.HttpServletResponse
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatNoException
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.thread.Threading
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.security.core.userdetails.UserDetailsService
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.web.filter.ServerHttpObservationFilter
import platform.pos.api.access.SecurityConfig
import platform.pos.api.platform.PageCursor
import java.io.ByteArrayInputStream
import java.net.Socket
import java.net.URI
import java.time.Duration
import java.util.UUID

/** What matters to whoever runs the service. */
@ExtendWith(OutputCaptureExtension::class)
class OperationsTest : ApiTest() {
    @Test
    fun `health and metrics have a port of their own`() {
        assertThat(management.send("GET", "/actuator/health/readiness")["status"].asString()).isEqualTo("UP")
        assertThat(management.send("GET", "/actuator/health/liveness")["status"].asString()).isEqualTo("UP")
        http.send("GET", "/api/office/v1/session")
        assertThat(management.text("/actuator/prometheus"))
            .contains(
                "http_server_requests_seconds_bucket",
                "hikaricp_connections_pending",
                "pos_outbox_oldest_seconds",
                "pos_journal_quarantined_total",
            )
        for (closed in listOf("env", "heapdump", "loggers", "beans", "shutdown")) {
            assertThat(management.send("GET", "/actuator/$closed").status).describedAs(closed).isEqualTo(401)
        }
        assertThat(http.send("GET", "/actuator/health").status).describedAs("on the public port").isEqualTo(401)
    }

    @Test
    fun `a till that fails before its route is known still counts as a till that failed`(
        @Autowired metrics: FilterRegistrationBean<ServerHttpObservationFilter>,
    ) {
        val request = MockHttpServletRequest("POST", "/api/register/v1/journal")

        // As PrincipalFilter does while the database is away.
        checkNotNull(metrics.filter).doFilter(request, MockHttpServletResponse()) { _, response ->
            (response as HttpServletResponse).status = 503
        }

        // The alarms look for this beginning, see monitoring/prometheus/rules.
        assertThat(management.text("/actuator/prometheus").lines())
            .filteredOn { it.startsWith("http_server_requests_seconds_count") && "status=\"503\"" in it }
            .anyMatch { "uri=\"/api/register/" in it }
    }

    @Test
    fun `the check from outside sees whether the way to the database is open, and which version answers`() {
        val answer = http.send("GET", "/api/health")

        assertThat(answer.status).isEqualTo(200)
        assertThat(answer["status"].asString()).isEqualTo("UP")
        assertThat(answer["version"].asString()).isNotEmpty()
        assertThat(answer.headers["cache-control"]).containsExactly("no-store")
    }

    /**
     * Before Java 24 a virtual thread that waits inside `synchronized` keeps the thread that carries it. Jackson waits like
     * that for the lock of Kotlin's reflection, and once all carriers are taken, whoever is next in the queue cannot run.
     * Nobody gets an answer any more. See docs/performance.md.
     */
    @Test
    fun `requests do not run on virtual threads`(@Autowired environment: Environment) {
        assertThat(Threading.VIRTUAL.isActive(environment)).isFalse()
    }

    /** The other way round the driver hangs up, and the database goes on working for nobody. */
    @Test
    fun `the database gives up on a query before the driver does`(@Autowired pool: HikariDataSource) {
        val database = JdbcClient.create(pool).sql("SHOW statement_timeout").query(String::class.java).single()
        val driver = pool.dataSourceProperties.getProperty("socketTimeout").toInt()

        assertThat(database).endsWith("s").doesNotEndWith("ms")
        assertThat(database.removeSuffix("s").toInt()).isBetween(1, driver - 1)
    }

    @Test
    fun `Spring has made up no user of its own`(@Autowired users: ObjectProvider<UserDetailsService>) {
        assertThat(users).isEmpty()
    }

    @Test
    fun `a body that is too large, or that hides its size, is refused before it is read`() {
        val till = Shop(http).till()

        val large = till.api.post("/journal", """{"entries":["${"x".repeat(4 * 1024 * 1024)}"]}""")
        val endless = till.api.stream("/journal", ByteArrayInputStream("{}".toByteArray()))

        assertThat(large.status).isEqualTo(413)
        assertThat(large.code).isEqualTo("body-too-large")
        assertThat(endless.status).isEqualTo(413)
    }

    /** Many programs send everything before they read. If the server hangs up meanwhile, they never see why. */
    @Test
    fun `whoever sends too much can read that it was too much`() {
        val body = ByteArray(12 * 1024 * 1024)
        val head = "POST /api/register/v1/journal HTTP/1.1\r\nHost: localhost\r\nContent-Length: ${body.size}\r\n\r\n"

        val answer =
            Socket("localhost", URI(address).port).use {
                it.getOutputStream().write(head.toByteArray() + body)
                it.getInputStream().bufferedReader().readLine()
            }

        assertThat(answer).startsWith("HTTP/1.1 413")
    }

    /** Each of them keeps a thread for as long as the server waits. Two hundred, and an instance answers nobody. */
    @Test
    fun `whoever stops in the middle of a request is soon given up`() {
        val half =
            "POST /api/register/v1/enrolment HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n" +
                "Content-Length: 1000\r\n\r\n{"

        Socket("localhost", URI(address).port).use {
            it.getOutputStream().write(half.toByteArray())
            val answer = it.getInputStream().bufferedReader()
            it.soTimeout = 15_000
            assertThat(answer.readLine()).startsWith("HTTP/1.1 408")
            it.soTimeout = 3_000
            assertThatNoException().describedAs("waits a second time").isThrownBy { answer.readText() }
        }
    }

    /** It runs again a moment later. An error in the log would get somebody out of bed. */
    @Test
    fun `a task in the background makes no fuss about a busy database`(
        @Autowired scheduler: ThreadPoolTaskScheduler,
        output: CapturedOutput,
    ) {
        val reason = "no connection is free ${UUID.randomUUID()}"
        val failing = Runnable { throw CannotCreateTransactionException(reason) }

        val task = scheduler.scheduleWithFixedDelay(failing, Duration.ofDays(1))

        await().untilAsserted {
            val logged = output.lines().filter { reason in it }
            assertThat(logged).hasSize(1).allSatisfy { assertThat(it).contains("\"level\":\"WARN\"") }
        }
        task.cancel(false)
    }

    @Test
    fun `a character that PostgreSQL cannot store is a mistake of the caller`() {
        val shop = Shop(http)
        val product = mapOf("sku" to "A", "name" to "Mug\u0000", "taxCategory" to "general", "priceCents" to 1000)
        val member = mapOf("phone" to "+12125550100", "name" to "Mia\u0000")

        val answers = listOf(
            shop.owner.put("/products", mapOf("products" to listOf(product))),
            shop.owner.get("/products?search=%00"),
            shop.till().api.post("/members", member),
        )

        assertThat(answers).allSatisfy {
            assertThat(it.status).isEqualTo(400)
            assertThat(it.code).isEqualTo("bad-request")
        }
    }

    @Test
    fun `a year that PostgreSQL does not know is a mistake of the caller`() {
        val shop = Shop(http)
        val after = PageCursor.of("+300000-01-01T00:00:00Z", UUID.randomUUID())
        // A year after the second one there is no date in Java either.
        val sales = listOf("%2B9999999-01-01", "%2B999999999-12-30").map { "/sales?from=$it&to=$it" }

        val answers = (sales + "/shifts?after=$after").map { shop.owner.get(it) }

        assertThat(answers).allSatisfy {
            assertThat(it.status).isEqualTo(400)
            assertThat(it.code).isEqualTo("bad-request")
        }
    }

    @Test
    fun `nothing personal and nothing secret reaches the log`(output: CapturedOutput) {
        val shop = Shop(http).apply { taxes() }
        val phone = "+1212555${(1000..9999).random()}"
        val name = "Mia ${UUID.randomUUID()}"
        val email = "${UUID.randomUUID()}@example.com"
        val invitation = shop.owner.post("/users", mapOf("email" to email, "name" to "Max", "role" to "MANAGER"))
        val token = invitation["token"].asString()
        shop.owner.get("/invitations/$token")
        val mug = shop.product("Mug", 1000)
        val till = shop.till().loadPrices()
        val sale = till.sale(mug to 1)
        till.hand(sale)
        val member = mapOf("phone" to phone, "name" to name)
        till.api.post("/members", member)
        assertThat(till.api.post("/members", member).status).describedAs("twice").isEqualTo(409)
        till.api.post("/members/lookup", mapOf("phone" to phone))
        till.api.post("/members/lookup", """{"phone": "$phone", broken""")
        till.api.get("/sales/${sale["receiptToken"]}")
        val stranger = http.Browser().also { it.get("/session") }
        assertThat(
            stranger.post("/session", mapOf("email" to email, "password" to Shop.PASSWORD)).status,
        ).isEqualTo(401)

        val log = TestAws.eventually { output.out.takeIf { "/sales/{receiptToken}" in it && "\"status\":401" in it } }
        assertThat(log).contains(shop.merchantId.toString())
        for (secret in listOf(phone, name, email, token, "${sale["receiptToken"]}", Shop.PASSWORD)) {
            assertThat(log).doesNotContain(secret)
        }
    }

    @Test
    fun `the log has a copy of who changed what, which outlives the database`(output: CapturedOutput) {
        val shop = Shop(http)
        val till = shop.till()

        assertThat(shop.owner.delete("/registers/${till.registerId}/token").status).isEqualTo(204)

        val line = TestAws.eventually {
            output.out.lines().lastOrNull { "register-locked-out" in it && till.registerId in it }
        }
        assertThat(line).contains("\"auditMerchant\":\"${shop.merchantId}\"", "auditUser")
    }

    @Test
    fun `passwords are hashed slowly and with a lot of memory`() {
        val hash = SecurityConfig(TestHttp.json).passwordEncoder().encode(Shop.PASSWORD)

        assertThat(hash).startsWith("\$argon2id\$v=19\$m=65536,t=3,p=1$")
    }
}
