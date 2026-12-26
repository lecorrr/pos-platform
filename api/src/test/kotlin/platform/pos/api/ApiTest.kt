package platform.pos.api

import org.junit.jupiter.api.parallel.ResourceAccessMode
import org.junit.jupiter.api.parallel.ResourceLock
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalManagementPort
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import platform.pos.schema.TestDatabase
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The whole application on a real port, with a real PostgreSQL and the AWS emulator. All tests share one application,
 * and each uses its own merchants, so the classes run side by side. What they do share is the clock: a class that moves
 * it runs alone.
 */
@ResourceLock("clock", mode = ResourceAccessMode.READ)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // They say goodbye after the last test, in the middle of what the build has to say.
    properties = [
        "logging.level.com.zaxxer.hikari=warn",
        "logging.level.io.awspring.cloud.sqs.listener=warn",
        "logging.level.org.springframework.boot.tomcat=warn",
    ],
)
@Import(ApiTest.TestBeans::class)
abstract class ApiTest {
    @LocalServerPort
    private var port: Int = 0

    @LocalManagementPort
    private var managementPort: Int = 0

    protected val address: String get() = "http://localhost:$port"

    protected val http: TestHttp by lazy { TestHttp(address) }

    /** Health and metrics. */
    protected val management: TestHttp by lazy { TestHttp("http://localhost:$managementPort") }

    @TestConfiguration(proxyBeanMethods = false)
    class TestBeans {
        @Bean
        @Primary
        fun testClock(): TestClock = TestClock

        /** The real one takes a quarter of a second on purpose, for each of the hundreds of sign-ins here. */
        @Bean
        @Primary
        fun fastPasswordEncoder(): PasswordEncoder = Argon2PasswordEncoder(16, 32, 1, 1024, 1)
    }

    companion object {
        const val RECEIPTS_ADDRESS = "https://receipts.example.com"

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            TestDatabase.app
            mapOf(
                "POS_DB_URL" to TestDatabase.jdbcUrl,
                "POS_DB_PASSWORD" to TestDatabase.APP_PASSWORD,
                "POS_SECURE_COOKIES" to "false",
                "POS_PROXIES" to "1",
                "POS_RECEIPTS_QUEUE" to TestAws.RECEIPTS_QUEUE,
                "POS_RECEIPTS_ADDRESS" to RECEIPTS_ADDRESS,
                "POS_SETTLEMENTS_BUCKET" to TestAws.SETTLEMENTS_BUCKET,
                "POS_SETTLEMENTS_QUEUE" to TestAws.SETTLEMENTS_QUEUE,
                "management.server.port" to "0",
                "spring.cloud.aws.endpoint" to TestAws.endpoint,
                "spring.cloud.aws.region.static" to "us-east-1",
                "spring.cloud.aws.credentials.access-key" to "test",
                "spring.cloud.aws.credentials.secret-key" to "test",
                "spring.cloud.aws.s3.path-style-access-enabled" to "true",
            ).forEach { (name, value) -> registry.add(name) { value } }
        }
    }
}

/** Runs at the real speed, but a test can move it forward, if it takes the clock with `@ResourceLock("clock")`. */
object TestClock : Clock() {
    @Volatile
    private var offset: Duration = Duration.ZERO

    fun <T> later(by: Duration, work: () -> T): T {
        val before = offset
        offset = before.plus(by)
        return try {
            work()
        } finally {
            offset = before
        }
    }

    override fun instant(): Instant = Instant.now().plus(offset)

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
}
