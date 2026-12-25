package platform.pos.api.platform

import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.UUID

/**
 * Who changed what. Written in the transaction of the change, so there is never one without the other.
 *
 * The log gets a copy once that is committed. It outlives the database: after a restore from a backup, it tells which
 * tills and people were locked out since then. So a subject is an id and nothing personal.
 */
@Component
class AuditLog(private val db: JdbcClient) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun add(merchantId: UUID, userId: UUID?, action: String, subject: Any) {
        val sql = """
            INSERT INTO audit_log (merchant_id, user_id, action, subject) VALUES (:merchant, :user, :action, :subject)
        """
        db.sql(sql, "merchant" to merchantId, "user" to userId, "action" to action, "subject" to "$subject").update()

        val copy = object : TransactionSynchronization {
            override fun afterCommit() {
                log.atInfo()
                    .addKeyValue("auditMerchant", merchantId)
                    .addKeyValue("auditUser", userId)
                    .addKeyValue("auditAction", action)
                    .addKeyValue("auditSubject", subject)
                    .log("audit")
            }
        }
        TransactionSynchronizationManager.registerSynchronization(copy)
    }
}
