package platform.pos.api.sales

import platform.pos.api.contract.register.SaleDto
import platform.pos.api.journal.Till
import java.util.UUID

/*
 * What this package tells the others. They listen in the same thread and the same transaction, so a sale is stored with
 * its points, its receipt and its match in a settlement, or not at all. This package knows none of them.
 */

data class SaleRecorded(val till: Till, val sale: SaleDto)

/** A refund is stored and so is its sale, whichever of the two came first. */
data class RefundMatched(val merchantId: UUID, val refundId: UUID, val saleId: UUID)

/** Money went into a drawer or a card terminal, or came out of it. */
data class MoneyMoved(val till: Till, val shiftId: UUID, val processorRefs: List<String>)
