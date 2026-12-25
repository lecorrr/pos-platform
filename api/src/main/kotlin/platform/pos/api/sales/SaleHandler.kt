package platform.pos.api.sales

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import platform.pos.api.catalog.PriceBooks
import platform.pos.api.contract.office.DiscrepancyKindDto.PRICE_DIFFERS
import platform.pos.api.contract.register.SaleDto
import platform.pos.api.discrepancies.Discrepancies
import platform.pos.api.discrepancies.Finding
import platform.pos.api.journal.EntryReader
import platform.pos.api.journal.JournalEntry
import platform.pos.api.journal.JournalHandler
import platform.pos.api.journal.UnusableEntry
import platform.pos.pricing.CartLine
import platform.pos.pricing.PricedCart
import platform.pos.pricing.Pricing

/** Stores a sale as the till made it, and reports it if the price book says something else. */
@Component
class SaleHandler(
    private val reader: EntryReader,
    private val priceBooks: PriceBooks,
    private val tables: SalesTables,
    private val matching: RefundMatching,
    private val discrepancies: Discrepancies,
    private val events: ApplicationEventPublisher,
) : JournalHandler {
    override val kind = "SALE"

    override fun apply(entry: JournalEntry) {
        val sale = reader.read<SaleDto>(entry)
        requireConsistent(sale)
        val priceBook = priceBooks.excerpt(entry.till.storeId, sale.priceBookVersion, sale.lines.map { it.productId })
        sale.lines.firstOrNull { it.productId !in priceBook.products }?.let {
            throw UnusableEntry("Price book ${sale.priceBookVersion} has no product ${it.productId}")
        }

        tables.insert(entry, sale, priceBook)
        comparePrice(entry, sale, priceBook)
        events.publishEvent(MoneyMoved(entry.till, sale.shiftId, sale.tenders.mapNotNull { it.card?.processorRef }))
        events.publishEvent(SaleRecorded(entry.till, sale))
        matching.saleArrived(entry.till.merchantId, sale.saleId)
    }

    private fun comparePrice(entry: JournalEntry, sale: SaleDto, priceBook: PriceBooks.Excerpt) {
        val expected = price(sale, priceBook)
        if (expected.netCents == sale.netCents && expected.taxCents == sale.taxCents) return

        val netByLine = expected.lines.associate { it.lineNo to it.netCents }
        val names = sale.lines
            .filter { it.netCents != netByLine[it.lineNo] }
            .map { priceBook.products.getValue(it.productId).name }
        val what = if (names.isEmpty()) "another tax" else "another price for ${shortList(names)}"
        discrepancies.report(
            entry.till.merchantId,
            Finding(
                PRICE_DIFFERS,
                subject = sale.saleId.toString(),
                detail = "Price book ${sale.priceBookVersion} has $what",
                storeId = entry.till.storeId,
                registerId = entry.till.registerId,
                saleId = sale.saleId,
                expectedCents = expected.totalCents(),
                actualCents = sale.netCents + sale.taxCents,
            ),
        )
    }

    private fun price(sale: SaleDto, priceBook: PriceBooks.Excerpt): PricedCart {
        val cart = sale.lines.map {
            val product = priceBook.products.getValue(it.productId)
            CartLine(it.lineNo, product.productId.toString(), product.taxCategory, product.priceCents, it.quantity)
        }
        return try {
            Pricing.price(priceBook.rules, cart, sale.rewardCents)
        } catch (nonsense: IllegalArgumentException) {
            throw UnusableEntry(nonsense.message.orEmpty())
        }
    }

    private fun shortList(names: List<String>) =
        names.take(3).joinToString() + if (names.size > 3) " and ${names.size - 3} more" else ""
}
