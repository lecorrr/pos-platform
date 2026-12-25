package platform.pos.api.reports

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.SaleDetailLineDto
import platform.pos.api.contract.office.SaleDetailTaxDto
import platform.pos.api.contract.office.SaleDetailTenderDto
import platform.pos.api.contract.office.SaleDetailsDto
import platform.pos.api.contract.office.SalePageDto
import platform.pos.api.contract.office.SaleSummaryDto
import platform.pos.api.contract.office.SalesApi
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.Page
import platform.pos.api.platform.PageCursor
import platform.pos.api.platform.ReceiptPages
import platform.pos.api.platform.all
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Sales as the office looks at them. */
@RestController
@RequestMapping(OFFICE_API)
class SalesController(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val receipts: ReceiptPages,
    private val principal: CurrentPrincipal,
) : SalesApi {
    private data class SaleRow(
        val saleId: UUID,
        val storeId: UUID,
        val registerId: UUID,
        val occurredAt: OffsetDateTime,
        val businessDate: LocalDate,
        val cashier: String,
        val totalCents: Long,
        val refundedCents: Long,
        val cashRoundingCents: Long,
        val receiptToken: String,
    ) {
        fun summary() = SaleSummaryDto(saleId, storeId, registerId, occurredAt, cashier, totalCents, refundedCents)
    }

    private data class SaleKey(val businessDate: LocalDate, val occurredAt: OffsetDateTime, val saleId: UUID)

    override fun listSales(from: LocalDate, to: LocalDate, storeId: UUID?, after: String?, limit: Int): SalePageDto {
        requirePeriod(from, to)
        return transactions.read(principal.office().merchantId) {
            val key = after?.let { cursor ->
                PageCursor.parse(cursor, parts = 3) { (day, at, id) ->
                    SaleKey(LocalDate.parse(day), OffsetDateTime.parse(at), UUID.fromString(id))
                }
            }
            val rows = db.sql(
                """
                $SALE
                WHERE business_date BETWEEN :from AND :to AND (:store::uuid IS NULL OR store_id = :store)
                  AND (:day::date IS NULL
                       OR (business_date, occurred_at, sale_id) < (:day::date, :occurredAt::timestamptz, :sale::uuid))
                ORDER BY business_date DESC, occurred_at DESC, sale_id DESC LIMIT :limit
                """,
                "from" to from,
                "to" to to,
                "store" to storeId,
                "day" to key?.businessDate,
                "occurredAt" to key?.occurredAt,
                "sale" to key?.saleId,
                "limit" to limit + 1,
            ).all<SaleRow>()
            val page = Page(rows, limit) { PageCursor.of(it.businessDate, it.occurredAt, it.saleId) }
            SalePageDto(page.items.map { it.summary() }, page.next)
        }
    }

    override fun getSale(saleId: UUID): SaleDetailsDto {
        val merchantId = principal.office().merchantId
        return transactions.read(merchantId) {
            val id = "sale" to saleId
            val sale =
                db.sql("$SALE WHERE sale_id = :sale", id).oneOrNull<SaleRow>() ?: throw ApiProblem.notFound("sale")
            SaleDetailsDto(
                summary = sale.summary(),
                lines = db.sql(LINES, id).all<SaleDetailLineDto>(),
                taxes = db.sql(TAXES, id).all<SaleDetailTaxDto>(),
                tenders = db.sql(TENDERS, id).all<SaleDetailTenderDto>(),
                cashRoundingCents = sale.cashRoundingCents,
                receiptAddress = "${receipts.of(merchantId)}/${sale.receiptToken}",
            )
        }
    }

    private companion object {
        const val SALE = """
            SELECT sale_id, store_id, register_id, occurred_at, business_date, cashier, cash_rounding_cents,
                   receipt_token,
                   net_cents + tax_cents + cash_rounding_cents AS total_cents,
                   (SELECT coalesce(sum(refunds.net_cents + refunds.tax_cents + refunds.cash_rounding_cents), 0)::bigint
                    FROM refunds
                    WHERE refunds.merchant_id = sales.merchant_id AND refunds.sale_id = sales.sale_id) AS refunded_cents
            FROM sales
        """
        const val LINES = """
            SELECT line_no, product_name, sale_lines.quantity, unit_price_cents,
                   promotion_cents + reward_cents AS saved_cents, net_cents, tax_cents,
                   coalesce(refunded.quantity, 0) AS refunded_quantity
            FROM sale_lines LEFT JOIN (
                SELECT line_no, sum(quantity)::int AS quantity
                FROM refunds JOIN refund_lines USING (merchant_id, refund_id) WHERE sale_id = :sale GROUP BY line_no
            ) refunded USING (line_no)
            WHERE sale_id = :sale ORDER BY line_no
        """
        const val TAXES = """
            SELECT tax_category, rate_millionths, taxable_cents, tax_cents FROM sale_taxes
            WHERE sale_id = :sale ORDER BY tax_category
        """
        const val TENDERS = """
            SELECT kind, tenders.amount_cents, card_brand || ' ' || card_last4 AS card, settled_on
            FROM tenders LEFT JOIN settled_payments USING (merchant_id, processor_ref)
                 LEFT JOIN settlements USING (merchant_id, settlement_id)
            WHERE sale_id = :sale ORDER BY tender_no
        """
    }
}

/** A year at most, so that no request reads the whole history. */
fun requirePeriod(from: LocalDate, to: LocalDate) {
    if (ChronoUnit.DAYS.between(from, to) !in 0..366) {
        throw ApiProblem.badRequest("to: not before from, and at most 366 days after it")
    }
}
