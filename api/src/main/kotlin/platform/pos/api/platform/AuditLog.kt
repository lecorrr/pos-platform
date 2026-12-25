package platform.pos.api.platform

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.util.UUID

/** Who changed what. Written in the transaction of the change, so there is never one without the other. */
@Component
class AuditLog(private val db: JdbcClient) {
    fun add(merchantId: UUID, userId: UUID?, action: String, subject: Any) {
        val sql = """
            INSERT INTO audit_log (merchant_id, user_id, action, subject) VALUES (:merchant, :user, :action, :subject)
        """
        db.sql(sql, "merchant" to merchantId, "user" to userId, "action" to action, "subject" to "$subject").update()
    }
}
