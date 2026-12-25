package platform.pos.api

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** What matters to whoever runs the service. */
class OperationsTest : ApiTest() {
    @Test
    fun `the check from outside sees whether the way to the database is open, and which version answers`() {
        val answer = http.send("GET", "/api/health")

        assertThat(answer.status).isEqualTo(200)
        assertThat(answer["status"].asString()).isEqualTo("UP")
        assertThat(answer["version"].asString()).isNotEmpty()
        assertThat(answer.headers["cache-control"]).containsExactly("no-store")
    }
}
