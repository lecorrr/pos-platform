package platform.pos.api.access

import jakarta.servlet.http.HttpServletRequest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.session.FindByIndexNameSessionRepository
import org.springframework.session.FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME
import org.springframework.session.Session
import org.springframework.session.jdbc.JdbcIndexedSessionRepository
import org.springframework.stereotype.Component
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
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
 * Sessions of the back office. A session holds two ids and nothing else. What the person may do is read again for
 * every request, so taking away somebody's access works at once.
 */
@Component
class OfficeSessions(
    private val transactions: MerchantTransactions,
    private val db: JdbcClient,
    private val sessions: FindByIndexNameSessionRepository<out Session>,
    private val clock: Clock,
) {
    fun start(request: HttpServletRequest, merchantId: UUID, userId: UUID) {
        // A new id, so that a session somebody planted in the browser before is worth nothing.
        request.getSession(false)?.invalidate()
        request.getSession(true).apply {
            setAttribute(MERCHANT, merchantId.toString())
            setAttribute(PRINCIPAL_NAME_INDEX_NAME, userId.toString())
        }
    }

    fun find(request: HttpServletRequest): OfficePrincipal? {
        val session = request.getSession(false) ?: return null
        val merchantId = (session.getAttribute(MERCHANT) as? String)?.let(UUID::fromString) ?: return null
        val userId = UUID.fromString(session.getAttribute(PRINCIPAL_NAME_INDEX_NAME) as String)

        if (Instant.ofEpochMilli(session.creationTime).plus(MAX_AGE).isBefore(clock.instant())) {
            session.invalidate()
            return null
        }
        return transactions.read(merchantId) {
            db.sql(
                "SELECT merchant_id, user_id, role FROM users WHERE user_id = :user AND removed_at IS NULL",
                "user" to userId,
            ).oneOrNull<OfficePrincipal>()
        }
    }

    fun endAll(userId: UUID) {
        sessions.findByPrincipalName(userId.toString()).keys.forEach(sessions::deleteById)
    }

    private companion object {
        const val MERCHANT = "merchantId"

        /** Even a session in constant use ends after a working day. */
        val MAX_AGE: Duration = Duration.ofHours(12)
    }
}
