package platform.pos.api

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalManagementPort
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

    @LocalManagementPort
    private var managementPort: Int = 0

    protected val address: String get() = "http://localhost:$port"

    protected val http: TestHttp by lazy { TestHttp(address) }

    /** Health and metrics. */
    protected val management: TestHttp by lazy { TestHttp("http://localhost:$managementPort") }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            TestDatabase.app
            mapOf(
                "POS_DB_URL" to TestDatabase.jdbcUrl,
                "POS_DB_PASSWORD" to TestDatabase.APP_PASSWORD,
                "management.server.port" to "0",
            ).forEach { (name, value) -> registry.add(name) { value } }
        }
    }
}
