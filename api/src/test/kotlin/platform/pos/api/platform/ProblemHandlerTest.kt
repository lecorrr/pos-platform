package platform.pos.api.platform

import jakarta.servlet.RequestDispatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource
import org.springframework.dao.CannotAcquireLockException
import org.springframework.test.web.servlet.assertj.MockMvcTester
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** What callers hear when something breaks. */
class ProblemHandlerTest {
    @RestController
    class Broken {
        @GetMapping("/database-is-away")
        fun away(): Nothing = throw CannotCreateTransactionException("Could not open JDBC Connection for transaction")

        @GetMapping("/deadlock")
        fun deadlock(): Nothing = throw CannotAcquireLockException("deadlock detected")

        @GetMapping("/bug")
        fun bug(): Nothing = error("+1 212 555 0100 has no name")
    }

    private val http = MockMvcTester.of(listOf(Broken())) { it.setControllerAdvice(ProblemHandler()).build() }

    @ParameterizedTest
    @ValueSource(strings = ["/database-is-away", "/deadlock"])
    fun `trouble with the database is worth another try`(path: String) {
        val answer = http.get().uri(path).exchange()

        assertThat(answer).hasStatus(503).hasHeader("Retry-After", "5")
        assertThat(answer).bodyJson().extractingPath("$.code").isEqualTo("try-again")
    }

    @Test
    fun `a bug is logged, and strangers do not hear what it was`() {
        val answer = http.get().uri("/bug").exchange()

        assertThat(answer).hasStatus(500)
        assertThat(answer).bodyJson().extractingPath("$.code").isEqualTo("internal")
        assertThat(answer).bodyText().doesNotContain("212")
    }

    @Test
    fun `what Spring refuses by itself has a code too`() {
        val answer = http.post().uri("/bug").exchange()

        assertThat(answer).hasStatus(405)
        assertThat(answer).bodyJson().extractingPath("$.code").isEqualTo("method-not-allowed")
    }

    @ParameterizedTest
    @CsvSource("400, bad-request", "500, internal")
    fun `what failed before it reached a route has one as well`(status: Int, code: String) {
        val http = MockMvcTester.of(EarlyFailures())
        val answer = http.get().uri("/error").requestAttr(RequestDispatcher.ERROR_STATUS_CODE, status).exchange()

        assertThat(answer).hasStatus(status)
        assertThat(answer).bodyJson().extractingPath("$.code").isEqualTo(code)
    }
}
