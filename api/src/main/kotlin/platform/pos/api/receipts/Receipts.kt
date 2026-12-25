package platform.pos.api.receipts

import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.platform.Outbox
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.sql
import platform.pos.api.sales.RefundMatched
import platform.pos.api.sales.SaleRecorded
import platform.pos.shared.ReceiptMessage
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Orders the page behind the link on every printed receipt. A function makes it, so that a rush of sales waits in a
 * queue and not in the tills.
 */
@Component
class Receipts(private val db: JdbcClient, private val outbox: Outbox) {
    private data class Head(
        val receiptToken: String,
        val merchantName: String,
        val storeName: String,
        val storeAddress: String,
        val timeZone: String,
        val occurredAt: OffsetDateTime,
        val registerName: String,
        val netCents: Long,
        val taxCents: Long,
        val cashRoundingCents: Long,
    )

    private data class Line(
        val name: String,
        val quantity: Int,
        val unitPriceCents: Long?,
        val savedCents: Long,
        val netCents: Long,
    )

    private data class Tax(val rateMillionths: Int, val taxCents: Long)

    private data class Tender(val label: String, val amountCents: Long)

    @EventListener
    fun on(event: SaleRecorded) = order(ReceiptMessage.Kind.SALE, event.till.merchantId, event.sale.saleId)

    /** Only now, because the names of the products are in the sale. */
    @EventListener
    fun on(event: RefundMatched) = order(ReceiptMessage.Kind.REFUND, event.merchantId, event.refundId)

    private fun order(kind: ReceiptMessage.Kind, merchantId: UUID, id: UUID) {
        val queries = when (kind) {
            ReceiptMessage.Kind.SALE -> SALE
            ReceiptMessage.Kind.REFUND -> REFUND
        }
        val head = db.sql(queries.head, "id" to id).one<Head>()
        val message = ReceiptMessage(
            merchantId = merchantId.toString(),
            receiptToken = head.receiptToken,
            kind = kind,
            merchantName = head.merchantName,
            storeName = head.storeName,
            storeAddress = head.storeAddress,
            timeZone = head.timeZone,
            occurredAt = head.occurredAt.toInstant().toString(),
            registerName = head.registerName,
            lines = db.sql(queries.lines, "id" to id).all<Line>().map {
                ReceiptMessage.Line(it.name, it.quantity, it.unitPriceCents, it.savedCents, it.netCents)
            },
            netCents = head.netCents,
            taxes = db.sql(queries.taxes, "id" to id).all<Tax>().map {
                ReceiptMessage.Tax(it.rateMillionths, it.taxCents)
            },
            taxCents = head.taxCents,
            cashRoundingCents = head.cashRoundingCents,
            tenders = db.sql(queries.tenders, "id" to id).all<Tender>().map {
                ReceiptMessage.Tender(it.label, it.amountCents)
            },
        )
        outbox.add("receipt", message.toJson())
    }

    private class Queries(val head: String, val lines: String, val taxes: String, val tenders: String)

    private companion object {
        fun head(table: String, id: String) = """
            SELECT receipt_token, merchants.name AS merchant_name, stores.name AS store_name,
                   address AS store_address, time_zone, occurred_at, registers.name AS register_name, net_cents,
                   tax_cents, cash_rounding_cents
            FROM $table JOIN merchants USING (merchant_id) JOIN stores USING (merchant_id, store_id)
                 JOIN registers USING (merchant_id, register_id)
            WHERE $id = :id
        """

        // What went back to the customer is below zero in the table. A receipt says "refunded" instead.
        fun tenders(id: String, sign: String) = """
            SELECT CASE kind WHEN 'CARD' THEN initcap(card_brand) || ' ending in ' || card_last4 ELSE 'Cash' END AS label,
                   $sign amount_cents AS amount_cents
            FROM tenders WHERE $id = :id ORDER BY tender_no
        """

        val SALE = Queries(
            head = head("sales", "sale_id"),
            lines = """
                SELECT product_name AS name, quantity, unit_price_cents, promotion_cents + reward_cents AS saved_cents,
                       net_cents
                FROM sale_lines WHERE sale_id = :id ORDER BY line_no
            """,
            taxes = """
                SELECT rate_millionths, sum(tax_cents)::bigint AS tax_cents FROM sale_taxes
                WHERE sale_id = :id AND rate_millionths > 0 GROUP BY rate_millionths ORDER BY rate_millionths
            """,
            tenders = tenders("sale_id", sign = ""),
        )

        val REFUND = Queries(
            head = head("refunds", "refund_id"),
            lines = """
                SELECT product_name AS name, refund_lines.quantity, NULL::bigint AS unit_price_cents, 0 AS saved_cents,
                       refund_lines.net_cents
                FROM refunds JOIN refund_lines USING (merchant_id, refund_id)
                     JOIN sale_lines USING (merchant_id, sale_id, line_no)
                WHERE refund_id = :id ORDER BY line_no
            """,
            taxes = """
                SELECT rate_millionths, sum(refund_lines.tax_cents)::bigint AS tax_cents
                FROM refunds JOIN refund_lines USING (merchant_id, refund_id)
                     JOIN sale_lines USING (merchant_id, sale_id, line_no)
                     JOIN sale_taxes USING (merchant_id, sale_id, tax_category)
                WHERE refund_id = :id AND rate_millionths > 0 GROUP BY rate_millionths ORDER BY rate_millionths
            """,
            tenders = tenders("refund_id", sign = "-"),
        )
    }
}
