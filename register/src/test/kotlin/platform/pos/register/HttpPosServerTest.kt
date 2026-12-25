package platform.pos.register

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import java.io.IOException
import java.net.ServerSocket
import java.time.Duration

class HttpPosServerTest {
    private val clock = MovableClock()
    private val requests = mutableListOf<HttpRequestData>()

    private fun server(answer: suspend MockRequestHandleScope.() -> HttpResponseData) = HttpPosServer(
        "https://pos.example.com",
        "secret",
        clock,
        MockEngine {
            requests += it
            answer()
        },
    )

    private fun answering(status: Int, body: String, vararg headers: Pair<String, List<String>>) =
        server { respond(body, HttpStatusCode.fromValue(status), headersOf(*headers)) }

    @Test
    fun `it speaks the contract`() = runBlocking<Unit> {
        val body = """{"memberId":"m-1","name":"Max","points":7,"addedInTheNextVersion":true}"""
        val server = answering(200, body, HttpHeaders.Date to listOf("Tue, 01 Dec 2026 14:55:00 GMT"))

        val member = server.member("+12125550123")

        assertThat(member.points).isEqualTo(7)
        val request = requests.single()
        assertThat("${request.method.value} ${request.url}")
            .isEqualTo("POST https://pos.example.com/api/register/v1/members/lookup")
        assertThat(request.headers[HttpHeaders.Authorization]).isEqualTo("Bearer secret")
        assertThat((request.body as TextContent).text).isEqualTo("""{"phone":"+12125550123"}""")
        assertThat(server.clockAhead).isEqualTo(Duration.ofMinutes(5))
    }

    @Test
    fun `a refusal says why`() {
        val body = """{"status":409,"title":"Conflict","detail":"Send from 5","code":"journal-gap","expectedSeq":5}"""

        val refusal = assertThrows<Refused> { runBlocking { answering(409, body).append(emptyList()) } }

        assertThat(refusal.code to refusal.expectedSeq).isEqualTo("journal-gap" to 5L)
    }

    /** The last one is the sign-in page of a shop's guest Wi-Fi. The till must not take it for an answer. */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            """503 | {"status":503,"detail":"later","code":"unavailable"}""",
            """429 | {"status":429,"detail":"later","code":"too-many"}""",
            "502 | <html>Bad gateway</html>",
            "401 | <html>Sign in to our proxy</html>",
            "302 | ''",
            "200 | <html>Welcome to our free Wi-Fi</html>",
        ],
    )
    fun `what is not our server is no answer`(status: Int, body: String) {
        assertThrows<Unreachable> { runBlocking { answering(status, body).state() } }
    }

    @Test
    fun `cancelling a request is never a failure`() = runBlocking<Unit> {
        lateinit var request: Job
        val server = server {
            respond(CancelledWhenRead { request }, headers = headersOf(HttpHeaders.ContentLength, "500"))
        }
        request = launch { server.state() }

        request.join()

        assertThat(request.isCancelled).isTrue()
        assertThat(requests).hasSize(1)
    }

    /** The answer is there, and its reader is cancelled just before looking at it. */
    @OptIn(InternalCoroutinesApi::class)
    private class CancelledWhenRead(private val body: ByteChannel = ByteChannel(), private val reader: () -> Job) :
        ByteReadChannel by body {
        override val isClosedForRead: Boolean
            get() {
                reader().cancel()
                // What Ktor's engine does then.
                body.cancel(reader().getCancellationException())
                return body.isClosedForRead
            }
    }

    @Test
    fun `no connection is no answer`() {
        assertThrows<Unreachable> { runBlocking { server { throw IOException("reset") }.state() } }

        val freePort = ServerSocket(0).use { it.localPort }
        assertThrows<Unreachable> { runBlocking { HttpPosServer("http://127.0.0.1:$freePort").state() } }
    }
}
