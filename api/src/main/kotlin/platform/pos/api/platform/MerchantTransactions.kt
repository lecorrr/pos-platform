package platform.pos.api.platform

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/**
 * The one way to the data of a merchant. PostgreSQL shows a transaction only the rows of the merchant named here, and
 * a query outside of it fails.
 */
@Component
class MerchantTransactions(manager: PlatformTransactionManager, private val db: JdbcClient) {
    private val writing = TransactionTemplate(manager)
    private val reading = TransactionTemplate(manager).apply { isReadOnly = true }
    private val savepoint =
        TransactionTemplate(manager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_NESTED }

    /**
     * Each statement in here sees what was committed when it starts. [MerchantLock] needs that: whoever had to wait for
     * it finds what the one before has done.
     */
    fun <T> write(merchantId: UUID, work: () -> T): T = writing.returning {
        showOnly(merchantId)
        work()
    }

    fun <T> read(merchantId: UUID, work: () -> T): T = reading.returning {
        showOnly(merchantId)
        work()
    }

    /** A part of a running transaction that can fail alone: what it did is undone, and the transaction goes on. */
    fun <T> withSavepoint(work: () -> T): T = savepoint.returning(work)

    private fun showOnly(merchantId: UUID) {
        db.sql(
            "SELECT set_config('app.merchant_id', :merchant, true)",
            "merchant" to merchantId.toString(),
        ).one<String>()
    }

    private fun <T> TransactionTemplate.returning(work: () -> T): T = execute { work() }
}
