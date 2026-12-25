package platform.pos.api.sales

import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import platform.pos.api.contract.register.RefundDto
import platform.pos.api.journal.EntryReader
import platform.pos.api.journal.JournalEntry
import platform.pos.api.journal.JournalHandler

/** Stores a refund as the till made it. The sale may be unknown yet. */
@Component
class RefundHandler(
    private val reader: EntryReader,
    private val tables: SalesTables,
    private val matching: RefundMatching,
    private val events: ApplicationEventPublisher,
) : JournalHandler {
    override val kind = "REFUND"

    override val needsExclusiveLock = true

    override fun apply(entry: JournalEntry) {
        val refund = reader.read<RefundDto>(entry)
        requireConsistent(refund)
        tables.insert(entry, refund)
        events.publishEvent(MoneyMoved(entry.till, refund.shiftId, refund.tenders.mapNotNull { it.card?.processorRef }))
        matching.refundArrived(entry.till, refund)
    }
}
