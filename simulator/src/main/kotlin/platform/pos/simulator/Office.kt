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
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import platform.pos.register.letCancellingWin
import platform.pos.simulator.contract.CredentialsDto
import platform.pos.simulator.contract.CurrentUserDto
import platform.pos.simulator.contract.DailySalesDto
import platform.pos.simulator.contract.EnrolmentCodeDto
import platform.pos.simulator.contract.NewPasswordDto
import platform.pos.simulator.contract.PriceBookChangeDto
import platform.pos.simulator.contract.ProductInputDto
import platform.pos.simulator.contract.ProductListDto
import platform.pos.simulator.contract.ProductPageDto
import platform.pos.simulator.contract.PromotionRequestDto
import platform.pos.simulator.contract.RegisterRequestDto
import platform.pos.simulator.contract.RunningPromotionDto
import platform.pos.simulator.contract.StoreDto
import platform.pos.simulator.contract.StoreRequestDto
import platform.pos.simulator.contract.StoreTaxesDto
import java.time.LocalDate

class OfficeFailed(val status: Int, message: String) : RuntimeException(message)

/** The back office, asked the way its web page asks it. */
class Office(private val address: String) : AutoCloseable {
    private val client = HttpClient(Java) {
        install(HttpCookies)
        install(HttpTimeout) { requestTimeoutMillis = 60_000 }
        letCancellingWin()
    }
    private val json = Json { ignoreUnknownKeys = true }

    override fun close() = client.close()

    /** @param invitation only the first time, to choose the password */
    suspend fun signIn(email: String, password: String, invitation: String? = null): CurrentUserDto {
        // The first answer brings the cookie that every change needs. Nobody is signed in yet, so it is a 401.
        client.request("$address$API/session")
        if (invitation != null) change(HttpMethod.Post, "/invitations/$invitation", NewPasswordDto(password))
        return change(HttpMethod.Post, "/session", CredentialsDto(email, password)).read()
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

    private suspend fun ask(path: String, vararg parameters: Pair<String, String?>): HttpResponse =
        client.request("$address$API$path") { parameters.forEach { (name, value) -> parameter(name, value) } }
            .orFail(path)

    private suspend inline fun <reified T : Any> change(
        method: HttpMethod,
        path: String,
        body: T? = null,
    ): HttpResponse = client.request("$address$API$path") {
        this.method = method
        header("X-XSRF-TOKEN", client.cookies(address)["XSRF-TOKEN"]?.value)
        if (body != null) setBody(TextContent(json.encodeToString(body), ContentType.Application.Json))
    }.orFail(path)

    private suspend fun HttpResponse.orFail(path: String): HttpResponse {
        if (!status.isSuccess()) throw OfficeFailed(status.value, "$path answered ${status.value}: ${bodyAsText()}")
        return this
    }

    private suspend inline fun <reified T> HttpResponse.read(): T = json.decodeFromString(bodyAsText())

    private companion object {
        const val API = "/api/office/v1"
    }
}
