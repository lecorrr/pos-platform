package platform.pos.api.platform

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Settles who comes first when two things that belong together arrive at the same moment: a sale at one till and its
 * refund at another, or a card payment and the settlement file that lists it. Without it, neither transaction would
 * see the other's rows, and both would report the other half as missing.
 *
 * What only adds rows shares the lock, so tills do not wait for each other. What looks for its other half takes it
 * alone. PostgreSQL gives it back at the end of the transaction.
 */
@Component
class MerchantLock(private val db: JdbcClient) {
    fun lockShared(merchantId: UUID) = take("pg_advisory_xact_lock_shared", merchantId)

    fun lockExclusive(merchantId: UUID) = take("pg_advisory_xact_lock", merchantId)

    private fun take(function: String, merchantId: UUID) {
        db.sql(
            "SELECT 1 FROM (SELECT $function(hashtextextended(:merchant, 0))) taken",
            "merchant" to "$merchantId",
        ).one<Int>()
    }
}
