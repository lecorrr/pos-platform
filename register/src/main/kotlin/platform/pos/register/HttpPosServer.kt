package platform.pos.register

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.fromHttpToGmtDate
import io.ktor.http.isSuccess
import io.ktor.http.takeFrom
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import platform.pos.register.contract.EnrolmentDto
import platform.pos.register.contract.EnrolmentRequestDto
import platform.pos.register.contract.JournalBatchDto
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.JournalReceiptDto
import platform.pos.register.contract.MemberDto
import platform.pos.register.contract.MemberLookupDto
import platform.pos.register.contract.MemberRequestDto
import platform.pos.register.contract.PriceBookChangesDto
import platform.pos.register.contract.ProblemDto
import platform.pos.register.contract.RedemptionDto
import platform.pos.register.contract.RedemptionRequestDto
import platform.pos.register.contract.RegisterStateDto
import platform.pos.register.contract.SoldSaleDto
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * The server over HTTP.
 *
 * Between a till and the server there is a shop's network, with proxies, and a Wi-Fi that answers everything with its
 * own sign-in page. So only an answer that has the form of the contract counts as one of our server.
 */
class HttpPosServer(
    private val address: String,
    private val token: String? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val engine: HttpClientEngine = Java.create(),
) : PosServer,
    AutoCloseable {
    private val client = HttpClient(engine) { timeouts() }

    @Volatile
    override var clockAhead: Duration? = null
        private set

    override suspend fun enrol(code: String): EnrolmentDto =
        call(HttpMethod.Post, "/enrolment", json.encodeToString(EnrolmentRequestDto(code)))

    override suspend fun state(): RegisterStateDto = call(HttpMethod.Get, "/state")

    override suspend fun priceBook(since: Long): PriceBookChangesDto = call(HttpMethod.Get, "/price-book?since=$since")

    override suspend fun append(entries: List<JournalEntryDto>): JournalReceiptDto =
        call(HttpMethod.Post, "/journal", json.encodeToString(JournalBatchDto(entries)))

    override suspend fun saleByReceipt(receiptToken: String): SoldSaleDto = call(HttpMethod.Get, "/sales/$receiptToken")

    override suspend fun member(phone: String): MemberDto =
        call(HttpMethod.Post, "/members/lookup", json.encodeToString(MemberLookupDto(phone)))

    override suspend fun join(phone: String, name: String): MemberDto =
        call(HttpMethod.Post, "/members", json.encodeToString(MemberRequestDto(phone, name)))

    override suspend fun redeem(redemptionId: String, memberId: String, points: Long): RedemptionDto = call(
        HttpMethod.Put,
        "/redemptions/$redemptionId",
        json.encodeToString(RedemptionRequestDto(memberId, points)),
    )

    override fun close() {
        client.close()
        engine.close()
    }

    private fun HttpClientConfig<*>.timeouts() {
        expectSuccess = false
        letCancellingWin()
        install(HttpTimeout) {
            connectTimeoutMillis = 5_000
            requestTimeoutMillis = 30_000
        }
    }

    private suspend inline fun <reified T> call(method: HttpMethod, path: String, body: String? = null): T {
        val request = HttpRequestBuilder().apply {
            url.takeFrom("$address/api/register/v1$path")
            this.method = method
            token?.let(::bearerAuth)
            if (body != null) setBody(TextContent(body, ContentType.Application.Json))
        }
        val (response, text) = try {
            client.request(request).let { it to it.bodyAsText() }
        } catch (failure: IOException) {
            // Ktor's timeouts are IOExceptions too.
            throw Unreachable("No connection to the server", failure)
        }
        val answer = if (response.status.isSuccess()) decode<T>(text) else null
        if (answer != null) return answer.also { compareClocks(response) }
        throw refusal(response, text) ?: Unreachable("Something else answered, with status ${response.status.value}")
    }

    /** Null when it is something that our server would not say. */
    private inline fun <reified T> decode(text: String): T? = try {
        json.decodeFromString<T>(text)
    } catch (_: SerializationException) {
        null
    }

    private fun refusal(response: HttpResponse, text: String): Exception? {
        val problem = decode<ProblemDto>(text) ?: return null
        val isTemporary = response.status.value >= 500 || response.status.value == 429
        return if (isTemporary) {
            Unreachable("The server is busy: ${problem.detail}")
        } else {
            Refused(response.status.value, problem.code, problem.detail, problem.expectedSeq)
        }
    }

    private fun compareClocks(response: HttpResponse) {
        val date = response.headers[HttpHeaders.Date] ?: return
        clockAhead = Duration.between(Instant.ofEpochMilli(date.fromHttpToGmtDate().timestamp), clock.instant())
    }

    private companion object {
        /** A server that is newer than the till may send more than it knows. */
        val json = Json { ignoreUnknownKeys = true }
    }
}

/**
 * Whoever is cancelled in the middle of a request gets to know that, and nothing else.
 *
 * Ktor may take the answer for an empty one then and fail because of its length. An exception like that is not taken for
 * the end of one coroutine. It ends everybody around it.
 */
fun HttpClientConfig<*>.letCancellingWin() = HttpResponseValidator {
    handleResponseExceptionWithRequest { _, _ -> currentCoroutineContext().ensureActive() }
}
