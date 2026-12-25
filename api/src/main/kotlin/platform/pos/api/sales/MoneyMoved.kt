package platform.pos.api.sales

import platform.pos.api.journal.Till
import java.util.UUID

/*
 * What this package tells the others. They listen in the same thread and the same transaction, so a sale is stored with
 * everything that follows from it, or not at all. This package knows none of them.
 */

/** Money went into a drawer or a card terminal, or came out of it. */
data class MoneyMoved(val till: Till, val shiftId: UUID, val processorRefs: List<String>)
