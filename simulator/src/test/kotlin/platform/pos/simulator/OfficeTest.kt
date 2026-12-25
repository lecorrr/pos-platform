package platform.pos.simulator

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatExceptionOfType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue

/** The office, with a server that answers what a test wants. */
class OfficeTest {
    private val answers = ConcurrentLinkedQueue<Pair<Int, String>>()
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { exchange ->
            val (status, body) = answers.remove()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(status, body.length.toLong())
            exchange.responseBody.use { it.write(body.encodeToByteArray()) }
        }
        start()
    }
    private val office = Office("http://127.0.0.1:${server.address.port}")

    @AfterEach
    fun stop() {
        office.close()
        server.stop(0)
    }

    @Test
    fun `a server that is too busy is asked again`() {
        answers += 503 to """{"code": "try-again"}"""
        answers += 200 to """{"version": 7, "changed": 0}"""

        val change = runBlocking { office.saveProducts(emptyList()) }

        assertThat(change.version).isEqualTo(7)
        assertThat(answers).isEmpty()
    }

    @Test
    fun `a server that says no is not asked again`() {
        answers += 409 to """{"code": "sku-taken"}"""
        answers += 200 to """{"version": 7, "changed": 0}"""

        assertThatExceptionOfType(OfficeFailed::class.java)
            .isThrownBy { runBlocking { office.saveProducts(emptyList()) } }
            .withMessageContaining("409")
        assertThat(answers).hasSize(1)
    }

    @Test
    fun `an owner who cannot sign in again now can do it later`() {
        val nobody = 401 to """{"code": "not-signed-in"}"""
        val olga =
            200 to """{"userId": "1", "email": "$EMAIL", "name": "Olga", "role": "OWNER", "merchantName": "Hudson"}"""
        val change = 200 to """{"version": 7, "changed": 0}"""
        // Signs in. The session ends, and signing in again fails. The second time it works.
        answers += listOf(nobody, olga, nobody, nobody, 500 to "{}", nobody, nobody, olga, change)

        runBlocking {
            office.signIn(EMAIL, "correct-horse-battery-staple")
            assertThatExceptionOfType(OfficeFailed::class.java)
                .isThrownBy { runBlocking { office.saveProducts(emptyList()) } }
                .withMessageContaining("500")
            assertThat(office.saveProducts(emptyList()).version).isEqualTo(7)
        }
    }

    private companion object {
        const val EMAIL = "olga@example.com"
    }
}
