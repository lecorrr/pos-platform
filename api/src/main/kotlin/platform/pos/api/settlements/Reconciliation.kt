package platform.pos.api.settlements

import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.contract.office.DiscrepancyKindDto.CARD_AMOUNT_DIFFERS
import platform.pos.api.contract.office.DiscrepancyKindDto.NOT_SETTLED
import platform.pos.api.contract.office.DiscrepancyKindDto.PAID_WITHOUT_SALE
import platform.pos.api.discrepancies.Discrepancies
import platform.pos.api.discrepancies.Finding
import platform.pos.api.platform.all
import platform.pos.api.platform.sql
import platform.pos.api.sales.MoneyMoved
import java.util.UUID

/**
 * Compares the card payments of the tills with what the processor paid out. Either can arrive first, because a till may
 * be offline for longer than the processor takes. So both ends ask the same questions, each about what is new to it.
 */
@Component
class Reconciliation(private val db: JdbcClient, private val discrepancies: Discrepancies) {
    @EventListener
    fun on(moved: MoneyMoved) {
        if (moved.processorRefs.isEmpty()) return
        val merchantId = moved.till.merchantId
        discrepancies.resolve(PAID_WITHOUT_SALE, moved.processorRefs, "The sale has arrived")
        compareSettled(merchantId, moved.processorRefs)
        reportMissing(merchantId, moved.processorRefs)
    }

    fun settled(merchantId: UUID, processorRefs: List<String>) {
        discrepancies.resolve(NOT_SETTLED, processorRefs, "The payment was settled")
        compareSettled(merchantId, processorRefs)
        reportMissing(merchantId, among = null)
    }

    private data class Difference(
        val processorRef: String,
        val settledCents: Long,
        val recordedCents: Long?,
        val storeId: UUID?,
        val registerId: UUID?,
        val saleId: UUID?,
    )

    /** Payments the processor paid out, but not as a till recorded them. */
    private fun compareSettled(merchantId: UUID, processorRefs: List<String>) {
        val differences = db.sql(
            """
            SELECT processor_ref, settled.amount_cents AS settled_cents, tenders.amount_cents AS recorded_cents,
                   tenders.store_id, tenders.register_id, coalesce(tenders.sale_id, refunds.sale_id) AS sale_id
            FROM settled_payments settled
                 LEFT JOIN tenders USING (merchant_id, processor_ref)
                 LEFT JOIN refunds
                     ON refunds.merchant_id = tenders.merchant_id AND refunds.refund_id = tenders.refund_id
            WHERE processor_ref = ANY(:refs) AND tenders.amount_cents IS DISTINCT FROM settled.amount_cents
            """,
            "refs" to processorRefs.toTypedArray(),
        ).all<Difference>()
        val (unknown, different) = differences.partition { it.recordedCents == null }
        discrepancies.report(
            merchantId,
            unknown.map {
                Finding(
                    PAID_WITHOUT_SALE,
                    subject = it.processorRef,
                    detail = "No till has reported payment ${it.processorRef}",
                    actualCents = it.settledCents,
                )
            },
        )
        discrepancies.report(
            merchantId,
            different.map {
                Finding(
                    CARD_AMOUNT_DIFFERS,
                    subject = it.processorRef,
                    detail = "The processor settled another amount for payment ${it.processorRef}",
                    storeId = it.storeId,
                    registerId = it.registerId,
                    saleId = it.saleId,
                    expectedCents = it.recordedCents,
                    actualCents = it.settledCents,
                )
            },
        )
    }

    private data class Missing(
        val processorRef: String,
        val amountCents: Long,
        val storeId: UUID,
        val registerId: UUID,
        val saleId: UUID?,
    )

    /**
     * Card payments the processor should have paid out by now. They are expected from the day of the first file on,
     * within three days, and nobody looks for them for longer than two months.
     *
     * @param among only these payments, or all
     */
    private fun reportMissing(merchantId: UUID, among: List<String>?) {
        // Not one query with "refs IS NULL OR", and in both places: PostgreSQL would go through months of payments for
        // each sale.
        val amongThese = if (among == null) "" else "AND processor_ref = ANY(:refs)"
        val missing = db.sql(
            """
            SELECT processor_ref, tenders.amount_cents, tenders.store_id, tenders.register_id,
                   coalesce(tenders.sale_id, refunds.sale_id) AS sale_id
            FROM (SELECT greatest(min(settled_on), max(settled_on) - 60) AS first_day, max(settled_on) - 3 AS last_day
                  FROM settlements WHERE state = 'IMPORTED') files
                 -- No arithmetic in here. With row-level security PostgreSQL would not use the index of the days then.
                 JOIN tenders ON business_date BETWEEN first_day AND last_day
                 LEFT JOIN refunds
                     ON refunds.merchant_id = tenders.merchant_id AND refunds.refund_id = tenders.refund_id
            WHERE kind = 'CARD' $amongThese
              AND NOT EXISTS (SELECT FROM settled_payments settled
                              WHERE settled.merchant_id = tenders.merchant_id
                                AND settled.processor_ref = tenders.processor_ref $amongThese)
            """,
            "refs" to among?.toTypedArray(),
        ).all<Missing>()
        discrepancies.report(
            merchantId,
            missing.map {
                Finding(
                    NOT_SETTLED,
                    subject = it.processorRef,
                    detail = "Payment ${it.processorRef} is in no settlement file so far",
                    storeId = it.storeId,
                    registerId = it.registerId,
                    saleId = it.saleId,
                    expectedCents = it.amountCents,
                )
            },
        )
    }
}
