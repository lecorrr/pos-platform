package platform.pos.api.reports

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.DailySalesDto
import platform.pos.api.contract.office.JurisdictionTaxDto
import platform.pos.api.contract.office.ProductSalesDto
import platform.pos.api.contract.office.ReportsApi
import platform.pos.api.contract.office.SalesTaxReportDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.Bulkhead
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.sql
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

@Configuration(proxyBeanMethods = false)
class ReportsConfig {
    /**
     * A report over a year keeps a connection to the database for a second or more. There are 15 of them, and if the
     * office could take them all, no till of any merchant would get an answer. See docs/performance.md.
     */
    @Bean
    fun reportsBulkhead() = Bulkhead(maxConcurrent = 3, maxWait = Duration.ofSeconds(10)) {
        ApiProblem(
            HttpStatus.SERVICE_UNAVAILABLE,
            "try-again",
            "Many reports are wanted right now, please try again in a few seconds",
        )
    }
}

/** Adds up what other packages store. It only reads, with SQL of its own. */
@RestController
@RequestMapping(OFFICE_API)
class ReportsController(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val principal: CurrentPrincipal,
    private val bulkhead: Bulkhead,
) : ReportsApi {
    /** What one jurisdiction gets, or without a jurisdiction, what nobody taxes. */
    private data class TaxRow(
        val jurisdiction: String?,
        val rateMillionths: Int,
        val taxableCents: Long,
        val dueCents: Long,
    )

    override fun getDailySales(from: LocalDate, to: LocalDate, storeId: UUID?): List<DailySalesDto> =
        report(from, to, storeId) { period -> db.sql(DAILY_SALES, *period).all() }

    override fun getTopProducts(from: LocalDate, to: LocalDate, storeId: UUID?, limit: Int): List<ProductSalesDto> =
        report(from, to, storeId) { period -> db.sql(TOP_PRODUCTS, *period, "limit" to limit).all() }

    override fun getSalesTax(from: LocalDate, to: LocalDate, storeId: UUID?): SalesTaxReportDto =
        report(from, to, storeId) { period ->
            val rows = db.sql(TAX_DUE, *period).all<TaxRow>()
            val jurisdictions = rows.mapNotNull { row ->
                row.jurisdiction?.let { JurisdictionTaxDto(it, row.rateMillionths, row.taxableCents, row.dueCents) }
            }
            SalesTaxReportDto(
                jurisdictions,
                exemptCents = rows.filter { it.jurisdiction == null }.sumOf { it.taxableCents },
                dueCents = jurisdictions.sumOf { it.dueCents },
                collectedCents = db.sql(TAX_COLLECTED, *period).one(),
            )
        }

    private fun <T> report(
        from: LocalDate,
        to: LocalDate,
        storeId: UUID?,
        query: (Array<Pair<String, Any?>>) -> T,
    ): T {
        requirePeriod(from, to)
        return bulkhead.execute {
            transactions.read(principal.office().merchantId) {
                db.sql(PLAN_EACH_PERIOD).update()
                query(arrayOf("from" to from, "to" to to, "store" to storeId))
            }
        }
    }

    private companion object {
        /**
         * After a few requests PostgreSQL would keep one plan for a day as well as for a year, and expect a handful of
         * rows from either. See docs/performance.md.
         */
        const val PLAN_EACH_PERIOD = "SET LOCAL plan_cache_mode = force_custom_plan"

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

        /**
         * What was taxable per store, category and version of the price book, because the rates depend on all three.
         * A refund counts in the period in which it was made, at the rates of its sale.
         */
        val TAXABLE = """
            SELECT sales.merchant_id, sales.store_id, tax_category, price_book_version, taxable_cents AS cents
            FROM sales JOIN sale_taxes USING (merchant_id, sale_id) WHERE ${inPeriod("sales")}
            UNION ALL
            SELECT sales.merchant_id, sales.store_id, tax_category, price_book_version, -refund_lines.net_cents
            FROM refunds JOIN refund_lines USING (merchant_id, refund_id)
                 JOIN sales USING (merchant_id, sale_id)
                 JOIN sale_lines USING (merchant_id, sale_id, line_no)
            WHERE ${inPeriod("refunds")}
        """

        /** The sums come first, because there are few of them, and the rates are looked up once for each. */
        val TAX_DUE = """
            SELECT jurisdiction, coalesce(rate_millionths, 0) AS rate_millionths, sum(cents)::bigint AS taxable_cents,
                   coalesce(round(sum(cents) * rate_millionths / 1000000), 0)::bigint AS due_cents
            FROM (
                SELECT merchant_id, store_id, tax_category, price_book_version, sum(cents) AS cents
                FROM ($TAXABLE) taxable GROUP BY merchant_id, store_id, tax_category, price_book_version
            ) sums LEFT JOIN tax_rates
                ON tax_rates.merchant_id = sums.merchant_id AND tax_rates.store_id = sums.store_id
                AND tax_rates.tax_category = sums.tax_category AND versions @> price_book_version
            GROUP BY jurisdiction, rate_millionths ORDER BY jurisdiction, rate_millionths
        """

        /** Without refunds of unknown sales, whose rates nobody knows yet. They are on the list of discrepancies. */
        val TAX_COLLECTED = """
            SELECT (SELECT coalesce(sum(tax_cents), 0) FROM sales WHERE ${inPeriod("sales")})::bigint
                 - (SELECT coalesce(sum(refunds.tax_cents), 0) FROM refunds JOIN sales USING (merchant_id, sale_id)
                    WHERE ${inPeriod("refunds")})::bigint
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
