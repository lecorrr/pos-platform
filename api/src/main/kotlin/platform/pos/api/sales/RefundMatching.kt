package platform.pos.api.sales

import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.contract.office.DiscrepancyKindDto.REFUND_TOO_LARGE
import platform.pos.api.contract.office.DiscrepancyKindDto.REFUND_WITHOUT_SALE
import platform.pos.api.contract.register.RefundDto
import platform.pos.api.discrepancies.Discrepancies
import platform.pos.api.discrepancies.Finding
import platform.pos.api.journal.Till
import platform.pos.api.platform.all
import platform.pos.api.platform.sql
import platform.pos.pricing.RefundShare
import java.util.UUID

/**
 * Brings refunds together with their sales. The till that sold may be offline for days, while the customer is back
 * tomorrow at another one, so either can arrive first. The outcome is the same.
 */
@Component
class RefundMatching(
    private val db: JdbcClient,
    private val discrepancies: Discrepancies,
    private val events: ApplicationEventPublisher,
) {
    private data class SoldLine(val lineNo: Int, val quantity: Int, val netCents: Long, val taxCents: Long)

    private data class RefundedLine(
        val refundId: UUID,
        val storeId: UUID,
        val registerId: UUID,
        val lineNo: Int,
        val quantity: Int,
        val netCents: Long,
        val taxCents: Long,
    )

    fun refundArrived(till: Till, refund: RefundDto) {
        val sold = soldLines(refund.saleId)
        if (sold.isEmpty()) {
            val detail = "The sale is unknown so far. The till that made it may be offline"
            val finding = Finding(
                REFUND_WITHOUT_SALE,
                subject = refund.refundId.toString(),
                detail = detail,
                storeId = till.storeId,
                registerId = till.registerId,
                saleId = refund.saleId,
                actualCents = refund.netCents + refund.taxCents,
            )
            discrepancies.report(till.merchantId, finding)
            return
        }
        match(till.merchantId, refund.saleId, sold, refundedLines(refund.saleId), refund.refundId)
    }

    fun saleArrived(merchantId: UUID, saleId: UUID) {
        val waiting = refundedLines(saleId)
        if (waiting.isEmpty()) return
        val sold = soldLines(saleId)
        val refundIds = waiting.map { it.refundId }.distinct()
        refundIds.forEachIndexed { index, refundId ->
            discrepancies.resolve(REFUND_WITHOUT_SALE, listOf(refundId.toString()), "The sale has arrived")
            // One after the other, as if each had come after the sale.
            val soFar = refundIds.take(index + 1).toSet()
            match(merchantId, saleId, sold, waiting.filter { it.refundId in soFar }, refundId)
        }
    }

    /** @param refunded all refunds of the sale up to and including the one that is matched */
    private fun match(
        merchantId: UUID,
        saleId: UUID,
        sold: List<SoldLine>,
        refunded: List<RefundedLine>,
        refundId: UUID,
    ) {
        val soldByLine = sold.associateBy { it.lineNo }
        val refundedByLine = refunded.groupBy { it.lineNo }
        val excessive = refunded.filter { it.refundId == refundId }.filter { line ->
            val soldLine = soldByLine[line.lineNo]
            soldLine == null || exceeds(soldLine, refundedByLine.getValue(line.lineNo))
        }
        if (excessive.isNotEmpty()) {
            val origin = excessive.first()
            val finding = Finding(
                REFUND_TOO_LARGE,
                subject = refundId.toString(),
                detail = "More was given back than was sold or paid, in line ${excessive.joinToString {
                    "${it.lineNo}"
                }}",
                storeId = origin.storeId,
                registerId = origin.registerId,
                saleId = saleId,
                expectedCents = sold.sumOf { it.netCents + it.taxCents },
                actualCents = refunded.sumOf { it.netCents + it.taxCents },
            )
            discrepancies.report(merchantId, finding)
        }
        events.publishEvent(RefundMatched(merchantId, refundId, saleId))
    }

    private fun exceeds(sold: SoldLine, refunds: List<RefundedLine>): Boolean {
        val quantity = refunds.sumOf { it.quantity }
        if (quantity > sold.quantity) return true
        val share = RefundShare.of(sold.netCents, sold.taxCents, sold.quantity, 0, quantity)
        // An offline till does not know of the refunds before its own, which can move a cent for each of them.
        val slack = refunds.size - 1
        return refunds.sumOf { it.netCents } > share.netCents + slack ||
            refunds.sumOf { it.taxCents } > share.taxCents + slack
    }

    private fun soldLines(saleId: UUID): List<SoldLine> = db.sql(
        "SELECT line_no, quantity, net_cents, tax_cents FROM sale_lines WHERE sale_id = :sale",
        "sale" to saleId,
    ).all()

    private fun refundedLines(saleId: UUID): List<RefundedLine> = db.sql(
        """
        SELECT refund_id, store_id, register_id, line_no, quantity, refund_lines.net_cents, refund_lines.tax_cents
        FROM refunds JOIN refund_lines USING (merchant_id, refund_id)
        WHERE sale_id = :sale ORDER BY occurred_at, refund_id, line_no
        """,
        "sale" to saleId,
    ).all()
}
