package platform.pos.simulator

import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.cookies.cookies
import io.ktor.client.plugins.cookies.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import platform.pos.register.Unreachable
import platform.pos.register.letCancellingWin
import platform.pos.simulator.contract.CredentialsDto
import platform.pos.simulator.contract.CurrentUserDto
import platform.pos.simulator.contract.DailySalesDto
import platform.pos.simulator.contract.DiscrepancyDto
import platform.pos.simulator.contract.DiscrepancyPageDto
import platform.pos.simulator.contract.EnrolmentCodeDto
import platform.pos.simulator.contract.NewPasswordDto
import platform.pos.simulator.contract.PriceBookChangeDto
import platform.pos.simulator.contract.ProductInputDto
import platform.pos.simulator.contract.ProductListDto
import platform.pos.simulator.contract.ProductPageDto
import platform.pos.simulator.contract.PromotionRequestDto
import platform.pos.simulator.contract.RegisterRequestDto
import platform.pos.simulator.contract.RunningPromotionDto
import platform.pos.simulator.contract.SettlementDto
import platform.pos.simulator.contract.SettlementPageDto
import platform.pos.simulator.contract.SettlementStateDto
import platform.pos.simulator.contract.SettlementUploadDto
import platform.pos.simulator.contract.SettlementUploadRequestDto
import platform.pos.simulator.contract.StoreDto
import platform.pos.simulator.contract.StoreRequestDto
import platform.pos.simulator.contract.StoreTaxesDto
import java.time.LocalDate
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class OfficeFailed(message: String) : RuntimeException(message)

/** Asks again after a moment, as people do when a server is too busy for them. */
internal suspend fun <T> retrying(ask: suspend () -> T): T {
    repeat(5) {
        try {
            return ask()
        } catch (_: Unreachable) {
            delay(5.seconds)
        }
    }
    return ask()
}

/** The back office, asked the way its web page asks it. */
class Office(private val address: String) : AutoCloseable {
    private val client = HttpClient(Java) {
        install(HttpCookies)
        install(HttpTimeout) { requestTimeoutMillis = 60_000 }
        letCancellingWin()
    }
    private val json = Json { ignoreUnknownKeys = true }
    private var credentials: CredentialsDto? = null

    override fun close() = client.close()

    /** @param invitation only the first time, to choose the password */
    suspend fun signIn(email: String, password: String, invitation: String? = null): CurrentUserDto {
        // The first answer brings the cookie that every change needs. Nobody is signed in yet, so it is a 401.
        client.request("$address$API/session")
        if (invitation != null) change(HttpMethod.Post, "/invitations/$invitation", NewPasswordDto(password))
        val user = change(HttpMethod.Post, "/session", CredentialsDto(email, password)).read<CurrentUserDto>()
        credentials = CredentialsDto(email, password)
        return user
    }

    suspend fun createStore(store: StoreRequestDto): StoreDto = change(HttpMethod.Post, "/stores", store).read()

    suspend fun setTaxes(storeId: String, taxes: StoreTaxesDto): PriceBookChangeDto =
        change(HttpMethod.Put, "/stores/$storeId/taxes", taxes).read()

    suspend fun saveProducts(products: List<ProductInputDto>): PriceBookChangeDto =
        change(HttpMethod.Put, "/products", ProductListDto(products)).read()

    suspend fun productId(sku: String): String =
        ask("/products", "search" to sku).read<ProductPageDto>().items.single { it.sku == sku }.productId

    suspend fun startPromotion(promotion: PromotionRequestDto): RunningPromotionDto =
        change(HttpMethod.Post, "/promotions", promotion).read()

    suspend fun endPromotion(promotionId: String) {
        change<Unit>(HttpMethod.Delete, "/promotions/$promotionId")
    }

    suspend fun createTill(storeId: String, name: String): EnrolmentCodeDto =
        change(HttpMethod.Post, "/registers", RegisterRequestDto(storeId, name)).read()

    suspend fun dailySales(from: LocalDate, to: LocalDate): List<DailySalesDto> =
        ask("/reports/daily-sales", "from" to "$from", "to" to "$to").read()

    suspend fun openDiscrepancies(): List<DiscrepancyDto> {
        val all = mutableListOf<DiscrepancyDto>()
        var next: String? = null
        do {
            val page = ask("/discrepancies", "open" to "true", "limit" to "200", "after" to next)
                .read<DiscrepancyPageDto>()
            all += page.items
            next = page.next
        } while (next != null)
        return all
    }

    /** Sends a settlement file straight to the storage, like a browser, and waits until the server has read it. */
    suspend fun settle(fileName: String, content: String): SettlementDto {
        val size = content.encodeToByteArray().size.toLong()
        val upload = change(HttpMethod.Post, "/settlements", SettlementUploadRequestDto(fileName, size))
            .read<SettlementUploadDto>()
        val answer = client.request(upload.url) {
            method = HttpMethod.parse(upload.method)
            upload.headers.filterKeys {
                it.lowercase() !in SET_BY_THE_BODY
            }.forEach { (name, value) -> header(name, value) }
            setBody(TextContent(content, ContentType.parse(upload.headers.entry("content-type"))))
        }
        check(answer.status.isSuccess()) { "The storage refused $fileName: ${answer.status} ${answer.bodyAsText()}" }
        repeat(100) {
            val settlement = ask("/settlements", "limit" to "200").read<SettlementPageDto>().items
                .firstOrNull { it.settlementId == upload.settlementId }
            if (settlement != null && settlement.state != SettlementStateDto.WAITING) return settlement
            delay(200.milliseconds)
        }
        error("Nobody has read $fileName after 20 seconds")
    }

    private fun Map<String, String>.entry(name: String) = entries.first { it.key.equals(name, ignoreCase = true) }.value

    private suspend fun ask(path: String, vararg parameters: Pair<String, String?>): HttpResponse = signedIn(path) {
        client.request("$address$API$path") { parameters.forEach { (name, value) -> parameter(name, value) } }
    }

    private suspend inline fun <reified T : Any> change(
        method: HttpMethod,
        path: String,
        body: T? = null,
    ): HttpResponse = signedIn(path) {
        client.request("$address$API$path") {
            this.method = method
            header("X-XSRF-TOKEN", client.cookies(address)["XSRF-TOKEN"]?.value)
            if (body != null) setBody(TextContent(json.encodeToString(body), ContentType.Application.Json))
        }
    }

    /** Sessions end, for instance after a restore from a backup. Then the owner signs in again. */
    private suspend fun signedIn(path: String, request: suspend () -> HttpResponse): HttpResponse = retrying {
        val answer = request()
        val known = credentials
        if (answer.status != HttpStatusCode.Unauthorized || known == null) return@retrying answer.orFail(path)
        // While it signs in, a 401 is about the password.
        credentials = null
        try {
            signIn(known.email, known.password)
        } finally {
            credentials = known
        }
        request().orFail(path)
    }

    private suspend fun HttpResponse.orFail(path: String): HttpResponse {
        if (status.isSuccess()) return this
        val answer = "$path answered ${status.value}: ${bodyAsText()}"
        throw if (status == HttpStatusCode.ServiceUnavailable) Unreachable(answer) else OfficeFailed(answer)
    }

    private suspend inline fun <reified T> HttpResponse.read(): T = json.decodeFromString(bodyAsText())

    private companion object {
        const val API = "/api/office/v1"
        val SET_BY_THE_BODY = setOf("content-type", "content-length")
    }
}
