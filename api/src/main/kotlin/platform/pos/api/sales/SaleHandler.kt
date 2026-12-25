package platform.pos.api.sales

import org.springframework.stereotype.Component
import platform.pos.api.catalog.PriceBooks
import platform.pos.api.contract.register.SaleDto
import platform.pos.api.journal.EntryReader
import platform.pos.api.journal.JournalEntry
import platform.pos.api.journal.JournalHandler
import platform.pos.api.journal.UnusableEntry

/** Stores a sale as the till made it. */
@Component
class SaleHandler(
    private val reader: EntryReader,
    private val priceBooks: PriceBooks,
    private val tables: SalesTables,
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
    }
}
