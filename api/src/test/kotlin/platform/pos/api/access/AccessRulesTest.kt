package platform.pos.api.access

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import org.yaml.snakeyaml.Yaml
import platform.pos.api.ApiTest
import platform.pos.api.Shop
import java.io.File
import java.util.UUID

/** Walks through every operation in the contracts, so a new one is covered as soon as it is described there. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccessRulesTest : ApiTest() {
    data class Operation(val method: String, val path: String, val isOpen: Boolean, val isForOwners: Boolean) {
        val name = "$method $path"

        override fun toString() = name
    }

    private val mine by lazy { Shop(http) }
    private val myTill by lazy { mine.till() }
    private val theirs by lazy { Belongings(Shop(http)) }

    /** One of everything that has an id. */
    private class Belongings(shop: Shop) {
        val ids: Map<String, String>

        init {
            shop.taxes()
            val product = shop.product("Mug", 1000)
            val half = mapOf(
                "productId" to product,
                "name" to "Half",
                "kind" to "PERCENT_OFF",
                "rateMillionths" to 500_000,
            )
            val promotion = shop.owner.post("/promotions", half)["promotionId"].asString()
            val till = shop.till().loadPrices()
            val sale = till.sale(product to 1)
            till.send(sale, till.entry("UNKNOWN", emptyMap()))
            val member = till.api.post("/members", mapOf("phone" to "+12125550123", "name" to "Mia"))
            shop.manager()
            ids = mapOf(
                "userId" to shop.owner.get("/users").body.values()
                    .first { it["role"].asString() == "MANAGER" }["userId"].asString(),
                "storeId" to shop.storeId,
                "registerId" to till.registerId,
                "productId" to product,
                "promotionId" to promotion,
                "saleId" to sale["saleId"].toString(),
                "memberId" to member["memberId"].asString(),
                "discrepancyId" to shop.discrepancies().single()["discrepancyId"].asString(),
                "receiptToken" to sale["receiptToken"].toString(),
                "redemptionId" to "${UUID.randomUUID()}",
            )
        }
    }

    /** Bodies that pass the checks of the contract, so that the answer is about who is asking. */
    private fun body(operation: Operation, ids: Map<String, String>): Any? = when (operation.name) {
        "POST /users" ->
            mapOf("email" to "${UUID.randomUUID()}@example.com", "name" to "Max", "role" to "OWNER")

        "POST /stores" ->
            mapOf("name" to "Queens", "address" to "1", "timeZone" to "America/New_York", "cashRounding" to "NONE")

        "PUT /stores/{storeId}/taxes" -> mapOf("categories" to emptyList<Any>())

        "POST /registers" -> mapOf("storeId" to ids["storeId"], "name" to "Till ${UUID.randomUUID()}")

        "PUT /products" ->
            mapOf("products" to listOf(mapOf("sku" to "A", "name" to "A", "taxCategory" to "a", "priceCents" to 1)))

        "POST /promotions" ->
            mapOf("productId" to ids["productId"], "name" to "A", "kind" to "PERCENT_OFF", "rateMillionths" to 1)

        "POST /discrepancies/{discrepancyId}/closing" -> mapOf("note" to "Looked at it")

        "POST /settlements" -> mapOf("fileName" to "a.csv", "sizeBytes" to 10)

        "POST /members/lookup" -> mapOf("phone" to "+12125550123")

        "PUT /redemptions/{redemptionId}" -> mapOf("memberId" to ids["memberId"], "points" to 1)

        "GET /users", "GET /stores", "GET /registers" -> null

        else -> if (operation.method in setOf("GET", "DELETE")) null else emptyMap<String, Any>()
    }

    private fun path(operation: Operation, ids: Map<String, String>): String {
        val path = operation.path.replace(Regex("\\{(\\w+)}")) {
            ids[it.groupValues[1]]
                ?: error("No example of ${it.value}")
        }
        val needsPeriod = operation.path == "/sales" || operation.path.startsWith("/reports/")
        return if (needsPeriod) "$path?from=2026-12-01&to=2026-12-02" else path
    }

    @ParameterizedTest
    @MethodSource("officeOperations")
    fun `nothing in the office is open without signing in`(operation: Operation) {
        val stranger = http.Browser().also { it.get("/session") }

        val answer = stranger.send(operation.method, path(operation, theirs.ids), body(operation, theirs.ids))

        assertThat(answer.status).isEqualTo(401)
        assertThat(answer.code).isEqualTo("not-signed-in")
    }

    @ParameterizedTest
    @MethodSource("officeOperations")
    fun `managers may do everything but what the contract keeps for owners`(operation: Operation) {
        val shop = Shop(http)
        val own = Belongings(shop).ids

        val answer = shop.manager().send(operation.method, path(operation, own), body(operation, own))

        if (operation.isForOwners) {
            assertThat(answer.code).isEqualTo("owners-only")
        } else {
            assertThat(answer.status).describedAs("${answer.body}").isBetween(200, 299)
        }
    }

    @ParameterizedTest
    @MethodSource("operationsWithId")
    fun `an owner cannot reach anything of another merchant`(operation: Operation) {
        val answer = mine.owner.send(operation.method, path(operation, theirs.ids), body(operation, theirs.ids))

        assertThat(answer.status).describedAs("${answer.body}").isEqualTo(404)
    }

    @ParameterizedTest
    @MethodSource("registerOperations")
    fun `a till needs its token`(operation: Operation) {
        val path = path(operation, theirs.ids)
        val body = body(operation, theirs.ids)

        assertThat(http.Till(null).send(operation.method, path, body).status).isEqualTo(401)
        assertThat(http.Till("x".repeat(43)).send(operation.method, path, body).status).isEqualTo(401)
    }

    @Test
    fun `a till cannot reach anything of another merchant`() {
        val ids = theirs.ids

        assertThat(myTill.api.get("/sales/${ids["receiptToken"]}").status).isEqualTo(404)
        val redemption = mapOf("memberId" to ids["memberId"], "points" to 1)
        assertThat(myTill.api.put("/redemptions/${UUID.randomUUID()}", redemption).status).isEqualTo(404)
    }

    @Test
    fun `a till is nobody in the office, and an owner is no till`() {
        assertThat(http.Till(null).send("GET", "/../../office/v1/users", null).status).isIn(400, 401)
        val cookies = mine.owner.cookies.cookieStore.cookies.joinToString("; ") { "$it" }
        assertThat(http.send("GET", "/api/register/v1/state", mapOf("Cookie" to cookies)).status).isEqualTo(401)
    }

    @Test
    fun `whatever is not in the contracts is closed`(
        @Autowired @Qualifier("requestMappingHandlerMapping") routes: RequestMappingHandlerMapping,
    ) {
        val served = routes.handlerMethods.keys
            .flatMap { route -> route.methodsCondition.methods.flatMap { m -> route.patternValues.map { "$m $it" } } }
            .filter { "/api/" in it }.toSet()
        val described = operations("office").map { "${it.method} /api/office/v1${it.path}" } +
            operations("register").map { "${it.method} /api/register/v1${it.path}" } +
            "GET /api/health"

        assertThat(served).containsExactlyInAnyOrderElementsOf(described)
        for (path in listOf("/", "/api", "/api/office/v2/users", "/actuator", "/actuator/health", "/error", "/admin")) {
            assertThat(http.send("GET", path).status).describedAs(path).isEqualTo(401)
        }
    }

    /** A till that hears it is not signed in asks for a new code, and a browser shows the form to sign in. */
    @Test
    fun `what fails before it reaches a route is not taken for a missing sign-in`() {
        // Spring's firewall refuses the semicolon. Whatever breaks in a filter takes the same way out.
        for (path in listOf("/api/register/v1/state;a=b", "/api/office/v1/session;a=b")) {
            // A program and a browser, for which Spring would rather have a page.
            for (accepted in listOf("application/json", "text/html")) {
                val answer = http.send("GET", path, mapOf("Accept" to accepted))

                assertThat(answer.status).describedAs(path).isEqualTo(400)
                assertThat(answer.code).describedAs(path).isEqualTo("bad-request")
            }
        }
    }

    /** Sessions are rows in the database. If strangers got one, anybody could fill it up. */
    @Test
    fun `only who signs in has a session`(@Autowired database: JdbcClient) {
        for (path in listOf("/api/office/v1/sales", "/api/register/v1/state", "/api/nowhere", "/")) {
            assertThat(http.send("GET", path).status).describedAs(path).isEqualTo(401)
        }

        val sessionsOfNobody = database.sql("SELECT count(*) FROM spring_session WHERE principal_name IS NULL")
        assertThat(sessionsOfNobody.query(Int::class.java).single()).isZero()
    }

    companion object {
        @JvmStatic
        fun officeOperations() = operations("office").filterNot { it.isOpen }

        @JvmStatic
        fun registerOperations() = operations("register").filterNot { it.isOpen }

        @JvmStatic
        fun operationsWithId() = officeOperations().filter { "Id}" in it.path }

        private fun operations(contract: String): List<Operation> {
            val yaml = Yaml().load<Map<String, Any?>>(File("../contracts/$contract.yaml").readText())
            return (yaml["paths"] as Map<*, *>).flatMap { (path, methods) ->
                (methods as Map<*, *>).map { (method, description) ->
                    val details = description as Map<*, *>
                    Operation(
                        method = "$method".uppercase(),
                        path = "$path",
                        isOpen = details["security"] == emptyList<Any>(),
                        isForOwners = "403" in (details["responses"] as Map<*, *>),
                    )
                }
            }
        }
    }
}
