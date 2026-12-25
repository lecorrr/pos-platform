package platform.pos.schema

import platform.pos.shared.SecretToken
import java.sql.Connection
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID
import javax.sql.DataSource

/** Signs up a merchant. Only an operator does this; there is no address on the internet for it. */
class NewMerchant(private val owner: DataSource, private val clock: Clock = Clock.systemUTC()) {
    data class Created(
        val merchantId: UUID,
        /** The first owner chooses a password with this. It is not stored and cannot be shown again. */
        val invitationToken: String,
        val expiresAt: OffsetDateTime,
    )

    /** @throws IllegalArgumentException if somebody signs in with this e-mail address already */
    fun create(merchantName: String, ownerName: String, ownerEmail: String): Created {
        val merchantId = UUID.randomUUID()
        val token = SecretToken.random()
        val expiresAt = OffsetDateTime.now(clock).plus(INVITATION_VALID)

        owner.connection.use { connection ->
            connection.autoCommit = false
            connection.execute("SELECT set_config('app.merchant_id', ?, true)", merchantId.toString())
            connection.execute("INSERT INTO merchants (merchant_id, name) VALUES (?, ?)", merchantId, merchantName)
            val invited = connection.execute(
                """
                WITH owner AS (
                    INSERT INTO users (merchant_id, email, name, role) VALUES (?, lower(?), ?, 'OWNER')
                    ON CONFLICT (email) WHERE removed_at IS NULL DO NOTHING RETURNING *
                )
                INSERT INTO invitations (token_hash, merchant_id, user_id, expires_at)
                SELECT ?, merchant_id, user_id, ? FROM owner
                """,
                merchantId,
                ownerEmail,
                ownerName,
                SecretToken.hash(token),
                expiresAt,
            )
            // Nothing is committed then. The message goes to a log, so it does not repeat the address.
            require(invited == 1) { "Somebody signs in with this e-mail address already" }
            connection.commit()
        }
        return Created(merchantId, token, expiresAt)
    }

    private fun Connection.execute(sql: String, vararg parameters: Any): Int =
        prepareStatement(sql.trimIndent()).use { statement ->
            parameters.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
            statement.execute()
            statement.updateCount
        }

    private companion object {
        val INVITATION_VALID: Duration = Duration.ofDays(3)
    }
}
