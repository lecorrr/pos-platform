package platform.pos.api

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What matters to whoever runs the service. */
class OperationsTest : ApiTest() {
    @Test
    fun `health and metrics have a port of their own`() {
        assertThat(management.send("GET", "/actuator/health/readiness")["status"].asString()).isEqualTo("UP")
        assertThat(management.send("GET", "/actuator/health/liveness")["status"].asString()).isEqualTo("UP")
        http.send("GET", "/api/health")
        assertThat(management.text("/actuator/prometheus"))
            .contains(
                "http_server_requests_seconds_bucket",
                "hikaricp_connections_pending",
            )
    }

    @Test
    fun `the check from outside sees whether the way to the database is open, and which version answers`() {
        val answer = http.send("GET", "/api/health")

        assertThat(answer.status).isEqualTo(200)
        assertThat(answer["status"].asString()).isEqualTo("UP")
        assertThat(answer["version"].asString()).isNotEmpty()
        assertThat(answer.headers["cache-control"]).containsExactly("no-store")
    }
}
