package platform.pos.api.access

import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.contract.office.CurrentUserDto
import platform.pos.api.contract.office.InvitationDto
import platform.pos.api.contract.office.InvitationRequestDto
import platform.pos.api.contract.office.IssuedInvitationDto
import platform.pos.api.contract.office.UserDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.shared.SecretToken
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

/** The people of a merchant. Everybody gets in by an invitation, which is also how a forgotten password is replaced. */
@Service
class Users(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val passwords: Passwords,
    private val sessions: OfficeSessions,
    private val audit: AuditLog,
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

    fun list(caller: OfficePrincipal): List<UserDto> {
        caller.requireOwner()
        return transactions.read(caller.merchantId) { db.sql("$USER ORDER BY users.name, user_id").all() }
    }

    fun invite(caller: OfficePrincipal, request: InvitationRequestDto): IssuedInvitationDto {
        caller.requireOwner()
        val email = request.email.lowercase()
        return transactions.write(caller.merchantId) {
            val userId = findUser(email) ?: add(caller.merchantId, email, request)
            val token = SecretToken.random()
            val expiresAt = OffsetDateTime.now(clock).plus(VALID)
            val sql = """
                INSERT INTO invitations (token_hash, merchant_id, user_id, expires_at)
                VALUES (:hash, :merchant, :user, :expires)
                ON CONFLICT ON CONSTRAINT invitations_one_per_user
                DO UPDATE SET token_hash = excluded.token_hash, expires_at = excluded.expires_at
            """
            db.sql(
                sql,
                "hash" to SecretToken.hash(token),
                "merchant" to caller.merchantId,
                "user" to userId,
                "expires" to expiresAt,
            ).update()
            audit.add(caller.merchantId, caller.userId, "user-invited", userId)
            IssuedInvitationDto(db.sql("$USER AND user_id = :user", "user" to userId).one(), token, expiresAt)
        }
    }

    private fun findUser(email: String): UUID? =
        db.sql("SELECT user_id FROM users WHERE email = :email AND removed_at IS NULL", "email" to email).oneOrNull()

    private fun add(merchantId: UUID, email: String, request: InvitationRequestDto): UUID = try {
        db.sql(
            """
            INSERT INTO users (merchant_id, email, name, role) VALUES (:merchant, :email, :name, :role)
            RETURNING user_id
            """,
            "merchant" to merchantId,
            "email" to email,
            "name" to request.name,
            "role" to request.role.name,
        ).one()
    } catch (_: DuplicateKeyException) {
        throw ApiProblem.conflict("address-in-use", "This address cannot be used")
    }

    fun remove(caller: OfficePrincipal, userId: UUID) {
        caller.requireOwner()
        if (userId == caller.userId) throw ApiProblem.conflict("own-account", "Nobody can remove themselves")
        transactions.write(caller.merchantId) {
            val removed = db.sql(
                "UPDATE users SET removed_at = now() WHERE user_id = :user AND removed_at IS NULL",
                "user" to userId,
            ).update()
            if (removed == 0) throw ApiProblem.notFound("user")
            listOf("passwords", "invitations").forEach { table ->
                db.sql(
                    "DELETE FROM $table WHERE merchant_id = :merchant AND user_id = :user",
                    "merchant" to caller.merchantId,
                    "user" to userId,
                ).update()
            }
            sessions.endAll(userId)
            audit.add(caller.merchantId, caller.userId, "user-removed", userId)
        }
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
            // Whoever used the old password is out.
            sessions.endAll(invited.userId)
            audit.add(invited.merchantId, invited.userId, "password-set", invited.userId)
        }
    }

    private fun invited(token: String): Invited = db.sql(
        "SELECT merchant_id, user_id FROM invitations WHERE token_hash = :hash AND expires_at > :now",
        "hash" to SecretToken.hash(token),
        "now" to OffsetDateTime.now(clock),
    ).oneOrNull() ?: throw ApiProblem.notFound("invitation")

    private companion object {
        val VALID: Duration = Duration.ofDays(3)
        const val USER = """
            SELECT user_id, name, users.email, role, password_hash IS NOT NULL AS signed_up
            FROM users LEFT JOIN passwords USING (merchant_id, user_id) WHERE removed_at IS NULL
        """
    }
}
