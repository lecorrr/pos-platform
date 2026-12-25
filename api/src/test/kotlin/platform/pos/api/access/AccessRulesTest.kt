package platform.pos.api.access

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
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
    private val theirs by lazy { Belongings(Shop(http)) }

    /** One of everything that has an id. */
    private class Belongings(shop: Shop) {
        val ids: Map<String, String>

        init {
            val till = shop.owner.post("/registers", mapOf("storeId" to shop.storeId, "name" to "Front"))
            shop.manager()
            ids = mapOf(
                "userId" to shop.owner.get("/users").body.values()
                    .first { it["role"].asString() == "MANAGER" }["userId"].asString(),
                "storeId" to shop.storeId,
                "registerId" to till["register"]["registerId"].asString(),
            )
        }
    }

    /** Bodies that pass the checks of the contract, so that the answer is about who is asking. */
    private fun body(operation: Operation, ids: Map<String, String>): Any? = when (operation.name) {
        "POST /users" ->
            mapOf("email" to "${UUID.randomUUID()}@example.com", "name" to "Max", "role" to "OWNER")

        "POST /stores" ->
            mapOf("name" to "Queens", "address" to "1", "timeZone" to "America/New_York", "cashRounding" to "NONE")

        "POST /registers" -> mapOf("storeId" to ids["storeId"], "name" to "Till ${UUID.randomUUID()}")

        "GET /users", "GET /stores", "GET /registers" -> null

        else -> if (operation.method in setOf("GET", "DELETE")) null else emptyMap<String, Any>()
    }

    private fun path(operation: Operation, ids: Map<String, String>): String {
        return operation.path.replace(Regex("\\{(\\w+)}")) {
            ids[it.groupValues[1]]
                ?: error("No example of ${it.value}")
        }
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

    @Test
    fun `whatever is not in the contracts is closed`(
        @Autowired @Qualifier("requestMappingHandlerMapping") routes: RequestMappingHandlerMapping,
    ) {
        val served = routes.handlerMethods.keys
            .flatMap { route -> route.methodsCondition.methods.flatMap { m -> route.patternValues.map { "$m $it" } } }
            .filter { "/api/" in it }.toSet()
        val described = operations("office").map { "${it.method} /api/office/v1${it.path}" } +
            "GET /api/health"

        assertThat(served).containsExactlyInAnyOrderElementsOf(described)
        for (path in listOf("/", "/api", "/api/office/v2/users", "/actuator", "/actuator/health", "/error", "/admin")) {
            assertThat(http.send("GET", path).status).describedAs(path).isEqualTo(401)
        }
    }

    companion object {
        @JvmStatic
        fun officeOperations() = operations("office").filterNot { it.isOpen }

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
