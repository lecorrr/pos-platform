package platform.pos.api

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import platform.pos.schema.TestDatabase

/**
 * The whole application on a real port, with a real PostgreSQL. All tests share one application.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class ApiTest {
    @LocalServerPort
    private var port: Int = 0

    protected val address: String get() = "http://localhost:$port"

    protected val http: TestHttp by lazy { TestHttp(address) }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            TestDatabase.app
            mapOf(
                "POS_DB_URL" to TestDatabase.jdbcUrl,
                "POS_DB_PASSWORD" to TestDatabase.APP_PASSWORD,
            ).forEach { (name, value) -> registry.add(name) { value } }
        }
    }
}
