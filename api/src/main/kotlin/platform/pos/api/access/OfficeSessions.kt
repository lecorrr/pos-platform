package platform.pos.api.access

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpSession
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.session.FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME
import org.springframework.session.jdbc.JdbcIndexedSessionRepository
import org.springframework.stereotype.Component
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.shared.SecretToken
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Spring Session could do this alone, but with a scheduler of its own. */
@Component
class ExpiredSessionCleanup(private val sessions: JdbcIndexedSessionRepository) {
    @Scheduled(cron = "0 * * * * *")
    fun run() = sessions.cleanUpExpiredSessions()
}

/**
 * Sessions of the back office. A session says who signed in, and with which password. Whether both are still good and
 * what the person may do is read again for every request, so taking away somebody's access works at once, and so does a
 * new password.
 *
 * While one release takes over from another, each reads the sessions of both. So a session can get something new in it,
 * but nothing that is there may change.
 */
@Component
class OfficeSessions(
    private val transactions: MerchantTransactions,
    private val db: JdbcClient,
    private val clock: Clock,
) {
    fun start(request: HttpServletRequest, account: Passwords.Account) {
        // A new id, so that a session somebody planted in the browser before is worth nothing.
        request.getSession(false)?.invalidate()
        request.getSession(true).apply {
            setAttribute(PASSWORD, SecretToken.hash(account.passwordHash))
            setAttribute(PRINCIPAL_NAME_INDEX_NAME, account.userId.toString())
            // Each of them is saved by itself, and the database can go away in between. Without the last one, it is no
            // session at all.
            setAttribute(MERCHANT, account.merchantId.toString())
        }
    }

    fun find(request: HttpServletRequest): OfficePrincipal? {
        val session = request.getSession(false) ?: return null
        val merchantId = session.id(MERCHANT) ?: return null
        val userId = session.id(PRINCIPAL_NAME_INDEX_NAME) ?: return null

        if (Instant.ofEpochMilli(session.creationTime).plus(MAX_AGE).isBefore(clock.instant())) {
            session.invalidate()
            return null
        }
        return transactions.read(merchantId) {
            db.sql(
                """
                SELECT merchant_id, user_id, role FROM users JOIN passwords USING (merchant_id, user_id)
                WHERE user_id = :user AND removed_at IS NULL
                  AND (:password::bytea IS NULL OR sha256(convert_to(password_hash, 'UTF8')) = :password)
                """,
                "user" to userId,
                "password" to session.getAttribute(PASSWORD),
            ).oneOrNull<OfficePrincipal>()
        }
    }

    private fun HttpSession.id(name: String): UUID? = (getAttribute(name) as? String)?.let(UUID::fromString)

    /** In the transaction of the caller. Those that 0.1 began say nothing about a password, so they have to be ended. */
    fun endAll(userId: UUID) {
        db.sql("DELETE FROM spring_session WHERE principal_name = :user", "user" to userId.toString()).update()
    }

    private companion object {
        const val MERCHANT = "merchantId"

        /** A hash of the stored hash, which itself has no business in another table. Sessions of 0.1 have none. */
        const val PASSWORD = "password"

        /** Even a session in constant use ends after a working day. */
        val MAX_AGE: Duration = Duration.ofHours(12)
    }
}
