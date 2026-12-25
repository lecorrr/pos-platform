package platform.pos.api.sales

import platform.pos.api.contract.register.RefundDto
import platform.pos.api.contract.register.SaleDto
import platform.pos.api.contract.register.TenderDto
import platform.pos.api.contract.register.TenderKindDto
import platform.pos.api.journal.UnusableEntry

/*
 * Whether an entry agrees with itself. If its own numbers do not add up, nobody knows which of them is true, so it goes
 * into quarantine. Whether they agree with the price book is another question: there the till's word counts.
 */

fun requireConsistent(sale: SaleDto) {
    requireDistinct("line", sale.lines.map { it.lineNo })
    requireDistinct("product", sale.lines.map { it.productId })
    for (line in sale.lines) {
        val net = line.unitPriceCents * line.quantity - line.promotionCents - line.rewardCents
        requireEqual("line ${line.lineNo}: net", line.netCents, net)
        if ((line.promotionId == null) != (line.promotionCents == 0L)) {
            throw UnusableEntry("line ${line.lineNo}: a promotion and what it saves belong together")
        }
    }
    requireEqual("net", sale.netCents, sale.lines.sumOf { it.netCents })
    requireEqual("tax", sale.taxCents, sale.lines.sumOf { it.taxCents })
    requireEqual("reward", sale.rewardCents, sale.lines.sumOf { it.rewardCents })
    requirePaid(sale.tenders, sale.netCents + sale.taxCents, sale.cashRoundingCents)
}

fun requireConsistent(refund: RefundDto) {
    requireDistinct("line", refund.lines.map { it.lineNo })
    requireEqual("net", refund.netCents, refund.lines.sumOf { it.netCents })
    requireEqual("tax", refund.taxCents, refund.lines.sumOf { it.taxCents })
    requirePaid(refund.tenders, refund.netCents + refund.taxCents, refund.cashRoundingCents)
}

private fun requirePaid(tenders: List<TenderDto>, totalCents: Long, cashRoundingCents: Long) {
    requireEqual("tenders", tenders.sumOf { it.amountCents }, totalCents + cashRoundingCents)
    if (cashRoundingCents != 0L && tenders.none { it.kind == TenderKindDto.CASH }) {
        throw UnusableEntry("cash rounding without cash")
    }
    if (tenders.any { (it.kind == TenderKindDto.CARD) != (it.card != null) }) {
        throw UnusableEntry("tenders: card details belong to card payments, and to nothing else")
    }
}

private fun requireEqual(what: String, stated: Long, computed: Long) {
    if (stated != computed) throw UnusableEntry("$what: $stated cents stated, but it adds up to $computed")
}

private fun requireDistinct(what: String, values: List<Any>) {
    val twice = values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull() ?: return
    throw UnusableEntry("$what $twice is there twice")
}
