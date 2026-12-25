package platform.pos.api.access

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.all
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
class SignInRateLimiter(private val db: JdbcClient, private val clock: Clock) {
    fun refuseIfTooMany(email: String, network: String) {
        val counts = count(network) + count(addressFrom(email, network))
        val (ofNetwork, ofAddress) = counts
        if (ofNetwork >= MAX_PER_NETWORK || ofAddress >= MAX_PER_ADDRESS) {
            throw ApiProblem(
                HttpStatus.TOO_MANY_REQUESTS,
                "too-many-attempts",
                "Too many attempts, please try again in 15 minutes",
            )
        }
    }

    fun recordFailure(email: String, network: String) {
        val sql = """
            INSERT INTO sign_in_failures (counted_hash, window_start, failures) VALUES (:hash, :window, 1)
            ON CONFLICT (counted_hash, window_start) DO UPDATE SET failures = sign_in_failures.failures + 1
        """
        listOf(network, addressFrom(email, network)).forEach {
            db.sql(sql, "hash" to SecretToken.hash(it), "window" to window()).update()
        }
        db.sql("DELETE FROM sign_in_failures WHERE window_start < :old", "old" to window().minusDays(1)).update()
    }

    private fun count(counted: String): List<Int> = db.sql(
        """
        SELECT coalesce(sum(failures), 0)::int FROM sign_in_failures
        WHERE counted_hash = :hash AND window_start = :window
        """,
        "hash" to SecretToken.hash(counted),
        "window" to window(),
    ).all()

    private fun addressFrom(email: String, network: String) = "$network $email"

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
