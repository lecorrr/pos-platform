package platform.pos.api.access

import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.sql
import platform.pos.shared.SecretToken
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Slows down guessing. Counted per network, and per address from one network. An address alone is never locked:
 * otherwise anybody could keep an owner out by guessing wrong on purpose.
 *
 * The counts are in the database, because the next attempt may reach another instance.
 */
@Component
class SignInRateLimiter(
    private val db: JdbcClient,
    private val transaction: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    private class Limit(counted: String, val max: Int) {
        val hash: ByteArray = SecretToken.hash(counted)
    }

    /**
     * Counts the attempt as a failure before [check] looks at the password. If failures were counted afterwards, all
     * guesses that arrive at the same moment would find the same low count. An attempt that was none is taken back: the
     * password was right, or nobody came to look at it.
     *
     * @param check returns null if the password is wrong
     */
    fun <T : Any> attempt(email: String, network: String, check: () -> T?): T? {
        // It may be over in the next window, and is taken back from this one all the same.
        val window = window()
        // Always in this order. Otherwise two attempts could each wait for the other.
        val limits = listOf(Limit(network, MAX_PER_NETWORK), Limit("$network $email", MAX_PER_ADDRESS))
        count(limits, window)
        var isFailure = false
        try {
            return check().also { isFailure = it == null }
        } finally {
            if (!isFailure) takeBack(limits, window)
        }
    }

    /** All or nothing, so whoever is out of attempts for one address uses up none of the network. */
    private fun count(limits: List<Limit>, window: OffsetDateTime) = transaction.executeWithoutResult {
        if (!limits.all { add(it, window) }) {
            throw ApiProblem(
                HttpStatus.TOO_MANY_REQUESTS,
                "too-many-attempts",
                "Too many attempts, please try again in 15 minutes",
            )
        }
    }

    /** False if there are as many as allowed. Then this one is not added. */
    private fun add(limit: Limit, window: OffsetDateTime): Boolean = db.sql(
        """
        INSERT INTO sign_in_failures AS counted (counted_hash, window_start, failures) VALUES (:hash, :window, 1)
        ON CONFLICT (counted_hash, window_start) DO UPDATE SET failures = counted.failures + 1
            WHERE counted.failures < :max
        """,
        "hash" to limit.hash,
        "window" to window,
        "max" to limit.max,
    ).update() == 1

    /** If that fails, one attempt too many stays counted. Nobody who knows the password is sent away for it. */
    private fun takeBack(limits: List<Limit>, window: OffsetDateTime) {
        val sql = """
            UPDATE sign_in_failures SET failures = failures - 1
            WHERE counted_hash = :hash AND window_start = :window AND failures > 0
        """
        try {
            transaction.executeWithoutResult {
                limits.forEach { db.sql(sql, "hash" to it.hash, "window" to window).update() }
            }
        } catch (failure: RuntimeException) {
            log.warn("An attempt that was no failure stays counted: {}", failure.message)
        }
    }

    @Scheduled(cron = "0 0 * * * *")
    fun forget() {
        db.sql("DELETE FROM sign_in_failures WHERE window_start < :old", "old" to window().minusDays(1)).update()
    }

    private fun window(): OffsetDateTime {
        val length = WINDOW.toSeconds()
        return Instant.ofEpochSecond(clock.instant().epochSecond / length * length).atOffset(ZoneOffset.UTC)
    }

    private companion object {
        const val MAX_PER_ADDRESS = 10
        const val MAX_PER_NETWORK = 50
        val WINDOW: Duration = Duration.ofMinutes(15)
    }
}
