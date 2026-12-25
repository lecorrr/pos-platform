package platform.pos.register.cli

import com.github.ajalt.clikt.command.test
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import platform.pos.register.FakeServer
import platform.pos.register.Kinds
import platform.pos.register.contract.JournalBatchDto
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/** The commands as somebody types them, and a server on this machine that answers them. */
class PosTillTest(@param:TempDir private val directory: Path) {
    private val shop = FakeServer()
    private val threads = Executors.newCachedThreadPool()

    /** The server answers when this is open. */
    @Volatile
    private var gate = CountDownLatch(0)

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext(PATH) { exchange -> exchange.use(::answer) }
        executor = threads
        start()
    }

    @AfterEach
    fun stop() {
        gate.countDown()
        server.stop(0)
        threads.shutdown()
    }

    private fun answer(exchange: HttpExchange) {
        gate.await()
        val body = exchange.requestBody.readAllBytes().decodeToString()
        val answer = runBlocking {
            when (val path = exchange.requestURI.path.removePrefix(PATH)) {
                "/enrolment" -> Json.encodeToString(shop.enrol(body))
                "/state" -> Json.encodeToString(shop.state())
                "/price-book" -> Json.encodeToString(shop.priceBook(since = 0))
                "/journal" -> Json.encodeToString(shop.append(Json.decodeFromString<JournalBatchDto>(body).entries))
                else -> error("No test needs $path")
            }
        }.toByteArray()
        exchange.sendResponseHeaders(200, answer.size.toLong())
        exchange.responseBody.write(answer)
    }

    private fun till(vararg words: String) = runBlocking { PosTill().test(listOf("--data=$directory/till", *words)) }

    private fun enrol() = till("enrol", "http://127.0.0.1:${server.address.port}/", "code")

    @Test
    fun `a shift from the first command to the last`() {
        assertThat(enrol().output).isEqualTo("This is Till 1 of Mia's Mugs, Brooklyn.\n")
        till("open", "Ada", "100.00")
        assertThat(till("prices", "tea").output).isEqualTo("TEA                   $4.99  The TEA\n")
        assertThat(till("sell", "MUG=2", "4006381333931", "--cash", "50").output)
            .contains("3 x The MUG", "Cash                                $50.00")
        assertThat(till("status").output).contains("Ada is working, $140.83 in the drawer")
        assertThat(till("close", "140.00").output).isEqualTo("The drawer is off by -$0.83\n")

        assertThat(shop.kinds()).containsExactly(Kinds.SHIFT_OPENED, Kinds.SALE, Kinds.SHIFT_CLOSED)
    }

    @Test
    fun `it says how much waits for a server that is slow to answer`() {
        enrol()
        till("open", "Ada", "100.00")
        gate = CountDownLatch(1)

        assertThat(till("sell", "TEA").stderr).isEqualTo("Not handed over yet: 1. The server takes too long\n")

        gate.countDown()
        assertThat(till("sync").stderr).isEmpty()
        assertThat(shop.kinds()).containsExactly(Kinds.SHIFT_OPENED, Kinds.SALE)
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            "sell MUG=many       | many is no number",
            "sell MUG --cash ten | ten is no amount in dollars and cents",
            "sell MUG --cash 0.5 | It costs $13.61, so $13.11 are missing",
            "sell HAT            | HAT",
        ],
    )
    fun `it explains what is wrong and sells nothing`(command: String, reason: String) {
        enrol()
        till("open", "Ada", "100.00")

        val refused = till(*command.split(' ').toTypedArray())

        assertThat(refused.statusCode).isNotZero()
        assertThat(refused.stderr).contains(reason)
        assertThat(shop.kinds()).containsExactly(Kinds.SHIFT_OPENED)
    }

    @Test
    fun `a till that nobody enrolled sells nothing`() {
        assertThat(till("sell", "MUG").stderr).contains("Enrol this till first")
    }

    private companion object {
        const val PATH = "/api/register/v1"
    }
}
