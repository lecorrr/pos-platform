package platform.pos.api.sales

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.register.SoldLineDto
import platform.pos.api.contract.register.SoldSaleDto
import platform.pos.api.contract.register.SoldSalesApi
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.REGISTER_API
import platform.pos.api.platform.all
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.time.OffsetDateTime
import java.util.UUID

/** Finds the sale behind a receipt, for a till that is about to refund something of it. */
@RestController
@RequestMapping(REGISTER_API)
class SoldSalesController(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val principal: CurrentPrincipal,
) : SoldSalesApi {
    private data class Found(val saleId: UUID, val occurredAt: OffsetDateTime)

    override fun getSaleByReceipt(receiptToken: String): SoldSaleDto =
        transactions.read(principal.register().merchantId) {
            val sale = db.sql(
                "SELECT sale_id, occurred_at FROM sales WHERE receipt_token = :token",
                "token" to receiptToken,
            ).oneOrNull<Found>() ?: throw ApiProblem.notFound("sale")
            val lines = db.sql(
                """
                SELECT line_no, product_name, sale_lines.quantity, net_cents, tax_cents,
                       coalesce(refunded.quantity, 0) AS refunded_quantity
                FROM sale_lines LEFT JOIN (
                    SELECT line_no, sum(quantity)::int AS quantity
                    FROM refunds JOIN refund_lines USING (merchant_id, refund_id) WHERE sale_id = :sale GROUP BY line_no
                ) refunded USING (line_no)
                WHERE sale_id = :sale ORDER BY line_no
                """,
                "sale" to sale.saleId,
            ).all<SoldLineDto>()
            SoldSaleDto(sale.saleId, sale.occurredAt, lines)
        }
}
