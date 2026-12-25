package platform.pos.api

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.security.core.userdetails.UserDetailsService
import platform.pos.api.access.SecurityConfig
import java.io.ByteArrayInputStream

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
    fun `the check from outside sees whether the way to the database is open, and which version answers`() {
        val answer = http.send("GET", "/api/health")

        assertThat(answer.status).isEqualTo(200)
        assertThat(answer["status"].asString()).isEqualTo("UP")
        assertThat(answer["version"].asString()).isNotEmpty()
        assertThat(answer.headers["cache-control"]).containsExactly("no-store")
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
