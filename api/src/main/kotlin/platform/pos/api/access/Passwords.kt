package platform.pos.api.access

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Component
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Passwords: checking one, and setting a new one. */
@Component
class Passwords(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val encoder: PasswordEncoder,
    private val rateLimiter: SignInRateLimiter,
    private val audit: AuditLog,
) {
    data class Account(val merchantId: UUID, val userId: UUID, val passwordHash: String)

    /** Checked when an address is unknown, so that the answer takes as long as for a known one. */
    private val dummyHash = checkNotNull(encoder.encode("nobody has this password"))

    /** Each check takes 64 MiB. Without a limit, a burst of attempts would take the memory of the whole service. */
    private val checks = Semaphore(MAX_CONCURRENT_CHECKS)

    fun authenticate(address: String, password: String, network: String): Account {
        val email = address.trim().lowercase()
        rateLimiter.refuseIfTooMany(email, network)

        val account =
            db.sql("SELECT merchant_id, user_id, password_hash FROM passwords WHERE email = :email", "email" to email)
                .oneOrNull<Account>()
        val matches = withOneCheck { encoder.matches(password, account?.passwordHash ?: dummyHash) }
        if (account == null || !matches) {
            rateLimiter.recordFailure(email, network)
            throw ApiProblem(HttpStatus.UNAUTHORIZED, "wrong-credentials", "The address or the password is wrong")
        }
        transactions.write(account.merchantId) {
            audit.add(account.merchantId, account.userId, "signed-in", account.userId)
        }
        return account
    }

    /** In the transaction of the caller. */
    fun set(merchantId: UUID, userId: UUID, email: String, password: String) {
        requireGoodPassword(password, email)
        val sql = """
            INSERT INTO passwords (email, merchant_id, user_id, password_hash) VALUES (:email, :merchant, :user, :hash)
            ON CONFLICT ON CONSTRAINT passwords_one_per_user
            DO UPDATE SET email = excluded.email, password_hash = excluded.password_hash
        """
        db.sql(
            sql,
            "email" to email,
            "merchant" to merchantId,
            "user" to userId,
            "hash" to withOneCheck { encoder.encode(password) },
        ).update()
    }

    private fun <T> withOneCheck(work: () -> T): T {
        if (!checks.tryAcquire(MAX_WAIT_SECONDS, TimeUnit.SECONDS)) {
            throw ApiProblem(
                HttpStatus.TOO_MANY_REQUESTS,
                "too-many-attempts",
                "Too many people are signing in, please try again",
            )
        }
        try {
            return work()
        } finally {
            checks.release()
        }
    }

    private companion object {
        const val MAX_CONCURRENT_CHECKS = 4
        const val MAX_WAIT_SECONDS = 5L
    }
}

/**
 * The rules of NIST SP 800-63B-4: length counts, and what is easy to guess is refused. No digits or signs are demanded,
 * and nothing expires.
 */
fun requireGoodPassword(password: String, email: String) {
    val lowerCase = password.lowercase()
    val problem =
        when {
            password.length < 15 -> "is shorter than 15 characters"
            lowerCase.toSet().size < 6 -> "repeats itself"
            email.substringBefore('@').let { it.length >= 4 && it in lowerCase } -> "contains your address"
            GUESSED_FIRST.any { it in lowerCase } -> "is one of the first that are guessed"
            else -> return
        }
    throw ApiProblem.badRequest("password: it $problem")
}

/** What passwords of 15 characters and more are usually made of when somebody has to choose one quickly. */
private val GUESSED_FIRST =
    listOf(
        "password",
        "passw0rd",
        "123456789",
        "987654321",
        "qwertyuiop",
        "qwerty123",
        "asdfghjkl",
        "1q2w3e4r",
        "1qaz2wsx",
        "abcdefghi",
        "iloveyou",
        "letmein",
        "welcome1",
        "administrator",
        "correcthorse",
        "monkey123",
        "changeme",
    )
