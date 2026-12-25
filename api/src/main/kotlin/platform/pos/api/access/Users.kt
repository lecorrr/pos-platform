package platform.pos.api.access

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.contract.office.CurrentUserDto
import platform.pos.api.contract.office.InvitationDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.shared.SecretToken
import java.time.Clock
import java.time.OffsetDateTime
import java.util.UUID

/** The people of a merchant. Everybody gets in by an invitation, which is also how a forgotten password is replaced. */
@Service
class Users(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val passwords: Passwords,
    private val sessions: OfficeSessions,
    private val clock: Clock,
) {
    private data class Invited(val merchantId: UUID, val userId: UUID)

    fun current(merchantId: UUID, userId: UUID): CurrentUserDto = transactions.read(merchantId) {
        val sql = """
            SELECT user_id, users.name, email, role, merchants.name AS merchant_name
            FROM users JOIN merchants USING (merchant_id) WHERE user_id = :user
        """
        db.sql(sql, "user" to userId).one()
    }

    fun invitation(token: String): InvitationDto {
        val invited = invited(token)
        return transactions.read(invited.merchantId) {
            val sql = """
                SELECT email, merchants.name AS merchant_name FROM users JOIN merchants USING (merchant_id)
                WHERE user_id = :user
            """
            db.sql(sql, "user" to invited.userId).one()
        }
    }

    fun accept(token: String, password: String) {
        val invited = invited(token)
        transactions.write(invited.merchantId) {
            val used = db.sql(
                "DELETE FROM invitations WHERE token_hash = :hash",
                "hash" to SecretToken.hash(token),
            ).update()
            if (used == 0) throw ApiProblem.notFound("invitation")
            val email = db.sql("SELECT email FROM users WHERE user_id = :user", "user" to invited.userId).one<String>()
            passwords.set(invited.merchantId, invited.userId, email, password)
        }
        // Whoever used the old password is out.
        sessions.endAll(invited.userId)
    }

    private fun invited(token: String): Invited = db.sql(
        "SELECT merchant_id, user_id FROM invitations WHERE token_hash = :hash AND expires_at > :now",
        "hash" to SecretToken.hash(token),
        "now" to OffsetDateTime.now(clock),
    ).oneOrNull() ?: throw ApiProblem.notFound("invitation")
}
