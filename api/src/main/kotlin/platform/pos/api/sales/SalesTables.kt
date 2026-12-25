package platform.pos.api.sales

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.catalog.PriceBooks
import platform.pos.api.contract.register.RefundDto
import platform.pos.api.contract.register.SaleDto
import platform.pos.api.contract.register.TenderDto
import platform.pos.api.journal.JournalEntry
import platform.pos.api.platform.sql
import platform.pos.api.platform.sqlForAll
import java.util.UUID

/** Writes sales and refunds into their tables. */
@Component
class SalesTables(private val db: JdbcClient, private val batches: NamedParameterJdbcOperations) {
    fun insert(entry: JournalEntry, sale: SaleDto, priceBook: PriceBooks.Excerpt) {
        db.sql(
            """
            INSERT INTO sales (merchant_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at,
                               business_date, price_book_version, member_id, net_cents, tax_cents, cash_rounding_cents,
                               receipt_token)
            VALUES (:merchant, :sale, :register, :seq, :store, :shift, :cashier, :occurredAt,
                    :day, :version, :member, :net, :tax, :rounding, :receiptToken)
            """,
            *origin(entry),
            "sale" to sale.saleId,
            "shift" to sale.shiftId,
            "cashier" to sale.cashier,
            "version" to sale.priceBookVersion,
            "member" to sale.memberId,
            "net" to sale.netCents,
            "tax" to sale.taxCents,
            "rounding" to sale.cashRoundingCents,
            "receiptToken" to sale.receiptToken,
        ).update()
        insertLines(entry, sale, priceBook)
        insertTaxes(entry, sale, priceBook)
        insertTenders(entry, sale.shiftId, sale.tenders, saleId = sale.saleId)
    }

    private fun insertLines(entry: JournalEntry, sale: SaleDto, priceBook: PriceBooks.Excerpt) {
        batches.sqlForAll(
            """
            INSERT INTO sale_lines (merchant_id, sale_id, line_no, product_id, product_name, tax_category, quantity,
                                    unit_price_cents, promotion_id, promotion_cents, reward_cents, net_cents, tax_cents)
            VALUES (:merchant, :sale, :line, :product, :name, :taxCategory, :quantity,
                    :unitPrice, :promotion, :promotionCents, :reward, :net, :tax)
            """,
            sale.lines.map {
                val product = priceBook.products.getValue(it.productId)
                mapOf(
                    "merchant" to entry.till.merchantId,
                    "sale" to sale.saleId,
                    "line" to it.lineNo,
                    "product" to it.productId,
                    "name" to product.name,
                    "taxCategory" to product.taxCategory,
                    "quantity" to it.quantity,
                    "unitPrice" to it.unitPriceCents,
                    "promotion" to it.promotionId,
                    "promotionCents" to it.promotionCents,
                    "reward" to it.rewardCents,
                    "net" to it.netCents,
                    "tax" to it.taxCents,
                )
            },
        )
    }

    private fun insertTaxes(entry: JournalEntry, sale: SaleDto, priceBook: PriceBooks.Excerpt) {
        val linesByCategory = sale.lines.groupBy { priceBook.products.getValue(it.productId).taxCategory }
        batches.sqlForAll(
            """
            INSERT INTO sale_taxes (merchant_id, sale_id, tax_category, rate_millionths, taxable_cents, tax_cents)
            VALUES (:merchant, :sale, :taxCategory, :rate, :taxable, :tax)
            """,
            linesByCategory.map { (taxCategory, lines) ->
                mapOf(
                    "merchant" to entry.till.merchantId,
                    "sale" to sale.saleId,
                    "taxCategory" to taxCategory,
                    "rate" to priceBook.rules.taxRateMillionths.getValue(taxCategory),
                    "taxable" to lines.sumOf { it.netCents },
                    "tax" to lines.sumOf { it.taxCents },
                )
            },
        )
    }

    fun insert(entry: JournalEntry, refund: RefundDto) {
        db.sql(
            """
            INSERT INTO refunds (merchant_id, refund_id, sale_id, register_id, seq, store_id, shift_id, cashier,
                                 occurred_at, business_date, net_cents, tax_cents, cash_rounding_cents, receipt_token)
            VALUES (:merchant, :refund, :sale, :register, :seq, :store, :shift, :cashier,
                    :occurredAt, :day, :net, :tax, :rounding, :receiptToken)
            """,
            *origin(entry),
            "refund" to refund.refundId,
            "sale" to refund.saleId,
            "shift" to refund.shiftId,
            "cashier" to refund.cashier,
            "net" to refund.netCents,
            "tax" to refund.taxCents,
            "rounding" to refund.cashRoundingCents,
            "receiptToken" to refund.receiptToken,
        ).update()
        batches.sqlForAll(
            """
            INSERT INTO refund_lines (merchant_id, refund_id, line_no, quantity, net_cents, tax_cents)
            VALUES (:merchant, :refund, :line, :quantity, :net, :tax)
            """,
            refund.lines.map {
                mapOf(
                    "merchant" to entry.till.merchantId,
                    "refund" to refund.refundId,
                    "line" to it.lineNo,
                    "quantity" to it.quantity,
                    "net" to it.netCents,
                    "tax" to it.taxCents,
                )
            },
        )
        // Money that goes back to the customer is below zero, so a drawer or a day is a plain sum.
        val paidBack = refund.tenders.map { it.copy(amountCents = -it.amountCents) }
        insertTenders(entry, refund.shiftId, paidBack, refundId = refund.refundId)
    }

    private fun insertTenders(
        entry: JournalEntry,
        shiftId: UUID,
        tenders: List<TenderDto>,
        saleId: UUID? = null,
        refundId: UUID? = null,
    ) {
        batches.sqlForAll(
            """
            INSERT INTO tenders (merchant_id, register_id, seq, tender_no, sale_id, refund_id, store_id, shift_id,
                                 occurred_at, business_date, kind, amount_cents, processor_ref, card_brand, card_last4)
            VALUES (:merchant, :register, :seq, :tenderNo, :sale, :refund, :store, :shift,
                    :occurredAt, :day, :kind, :amount, :processorRef, :brand, :last4)
            """,
            tenders.mapIndexed { index, tender ->
                mapOf(
                    *origin(entry),
                    "tenderNo" to index + 1,
                    "sale" to saleId,
                    "refund" to refundId,
                    "shift" to shiftId,
                    "kind" to tender.kind.name,
                    "amount" to tender.amountCents,
                    "processorRef" to tender.card?.processorRef,
                    "brand" to tender.card?.brand,
                    "last4" to tender.card?.last4,
                )
            },
        )
    }

    private fun origin(entry: JournalEntry): Array<Pair<String, Any?>> = arrayOf(
        "merchant" to entry.till.merchantId,
        "register" to entry.till.registerId,
        "store" to entry.till.storeId,
        "seq" to entry.seq,
        "occurredAt" to entry.occurredAt,
        "day" to entry.businessDate,
    )
}
