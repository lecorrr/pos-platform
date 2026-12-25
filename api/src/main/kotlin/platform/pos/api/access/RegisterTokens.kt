package platform.pos.api.access

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.shared.SecretToken
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

/** What a till shows to say which till it is: first a one-time code, from then on a token of its own. */
@Component
class RegisterTokens(private val db: JdbcClient, private val clock: Clock) {
    private val random = SecureRandom()

    data class EnrolmentCode(val code: String, val expiresAt: OffsetDateTime)

    fun find(token: String): RegisterPrincipal? = db.sql(
        "SELECT merchant_id, register_id FROM register_tokens WHERE token_hash = :hash",
        "hash" to SecretToken.hash(token),
    ).oneOrNull()

    /** A token for the till. The one before stops working. */
    fun issue(caller: RegisterPrincipal): String {
        val token = SecretToken.random()
        val sql = """
            INSERT INTO register_tokens (token_hash, merchant_id, register_id) VALUES (:hash, :merchant, :register)
            ON CONFLICT ON CONSTRAINT register_tokens_one_per_register
            DO UPDATE SET token_hash = excluded.token_hash, issued_at = now()
        """
        db.sql(
            sql,
            "hash" to SecretToken.hash(token),
            "merchant" to caller.merchantId,
            "register" to caller.registerId,
        ).update()
        return token
    }

    /** The code first, as in an enrolment. Otherwise each of the two could have what the other one waits for. */
    fun revoke(merchantId: UUID, registerId: UUID) {
        val till = arrayOf<Pair<String, Any>>("merchant" to merchantId, "register" to registerId)
        db.sql("DELETE FROM enrolment_codes WHERE merchant_id = :merchant AND register_id = :register", *till).update()
        db.sql("DELETE FROM register_tokens WHERE merchant_id = :merchant AND register_id = :register", *till).update()
    }

    /** 60 random bits: short enough to type, and with half an hour to use it too long to guess. */
    fun issueCode(merchantId: UUID, registerId: UUID): EnrolmentCode {
        val code = List(3) { group() }.joinToString("-")
        val expiresAt = OffsetDateTime.now(clock).plus(CODE_VALID)
        val sql = """
            INSERT INTO enrolment_codes (code_hash, merchant_id, register_id, expires_at)
            VALUES (:hash, :merchant, :register, :expires)
            ON CONFLICT ON CONSTRAINT enrolment_codes_one_per_register
            DO UPDATE SET code_hash = excluded.code_hash, expires_at = excluded.expires_at
        """
        db.sql(
            sql,
            "hash" to SecretToken.hash(code),
            "merchant" to merchantId,
            "register" to registerId,
            "expires" to expiresAt,
        ).update()
        return EnrolmentCode(code, expiresAt)
    }

    /** Which till the code is for. */
    fun findByCode(code: String): RegisterPrincipal? = db.sql(
        "SELECT merchant_id, register_id FROM enrolment_codes WHERE code_hash = :hash AND expires_at > :now",
        "hash" to SecretToken.hash(code),
        "now" to OffsetDateTime.now(clock),
    ).oneOrNull()

    /** False if somebody else has used it meanwhile. */
    fun useCode(code: String): Boolean =
        db.sql("DELETE FROM enrolment_codes WHERE code_hash = :hash", "hash" to SecretToken.hash(code)).update() == 1

    private fun group(): String = String(CharArray(4) { ALPHABET[random.nextInt(ALPHABET.length)] })

    private companion object {
        /** Base 32: no 0, 1 or 8, which are taken for O, I and B. */
        const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val CODE_VALID: Duration = Duration.ofMinutes(30)
    }
}
