package platform.pos.api.reports

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.DailySalesDto
import platform.pos.api.contract.office.ProductSalesDto
import platform.pos.api.contract.office.ReportsApi
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.all
import platform.pos.api.platform.sql
import java.time.LocalDate
import java.util.UUID

/** Adds up what other packages store. It only reads, with SQL of its own. */
@RestController
@RequestMapping(OFFICE_API)
class ReportsController(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val principal: CurrentPrincipal,
) : ReportsApi {
    override fun getDailySales(from: LocalDate, to: LocalDate, storeId: UUID?): List<DailySalesDto> =
        report(from, to, storeId) { period -> db.sql(DAILY_SALES, *period).all() }

    override fun getTopProducts(from: LocalDate, to: LocalDate, storeId: UUID?, limit: Int): List<ProductSalesDto> =
        report(from, to, storeId) { period -> db.sql(TOP_PRODUCTS, *period, "limit" to limit).all() }

    private fun <T> report(
        from: LocalDate,
        to: LocalDate,
        storeId: UUID?,
        query: (Array<Pair<String, Any?>>) -> T,
    ): T {
        requirePeriod(from, to)
        return transactions.read(principal.office().merchantId) {
            query(arrayOf("from" to from, "to" to to, "store" to storeId))
        }
    }

    private companion object {
        fun inPeriod(table: String) =
            "$table.business_date BETWEEN :from AND :to AND (:store::uuid IS NULL OR $table.store_id = :store)"

        val DAILY_SALES = """
            SELECT day, coalesce(sales, 0) AS sales,
                   coalesce(sold.net_cents, 0) AS net_cents, coalesce(sold.tax_cents, 0) AS tax_cents,
                   coalesce(refunded.net_cents, 0) AS refund_net_cents,
                   coalesce(refunded.tax_cents, 0) AS refund_tax_cents,
                   coalesce(cash_cents, 0) AS cash_cents, coalesce(card_cents, 0) AS card_cents
            FROM (
                SELECT business_date AS day, count(*) AS sales, sum(net_cents)::bigint AS net_cents,
                       sum(tax_cents)::bigint AS tax_cents
                FROM sales WHERE ${inPeriod("sales")} GROUP BY day
            ) sold FULL JOIN (
                SELECT business_date AS day, sum(net_cents)::bigint AS net_cents, sum(tax_cents)::bigint AS tax_cents
                FROM refunds WHERE ${inPeriod("refunds")} GROUP BY day
            ) refunded USING (day) LEFT JOIN (
                SELECT business_date AS day, sum(amount_cents) FILTER (WHERE kind = 'CASH')::bigint AS cash_cents,
                       sum(amount_cents) FILTER (WHERE kind = 'CARD')::bigint AS card_cents
                FROM tenders WHERE ${inPeriod("tenders")} GROUP BY day
            ) paid USING (day)
            ORDER BY day
        """

        val TOP_PRODUCTS = """
            SELECT product_id, max(name) AS name, sum(quantity)::bigint AS quantity, sum(cents)::bigint AS net_cents
            FROM (
                SELECT product_id, product_name AS name, quantity, sale_lines.net_cents AS cents
                FROM sales JOIN sale_lines USING (merchant_id, sale_id) WHERE ${inPeriod("sales")}
                UNION ALL
                SELECT product_id, product_name, -refund_lines.quantity, -refund_lines.net_cents
                FROM refunds JOIN refund_lines USING (merchant_id, refund_id)
                     JOIN sale_lines USING (merchant_id, sale_id, line_no)
                WHERE ${inPeriod("refunds")}
            ) moved
            GROUP BY product_id ORDER BY net_cents DESC, product_id LIMIT :limit
        """
    }
}
