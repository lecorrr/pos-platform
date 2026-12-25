package platform.pos.simulator

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import platform.pos.register.JournalFile
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.RefundDto
import platform.pos.register.contract.SaleDto
import platform.pos.register.contract.TenderDto
import platform.pos.register.contract.TenderKindDto
import platform.pos.simulator.contract.DailySalesDto
import platform.pos.simulator.contract.DiscrepancyDto
import platform.pos.simulator.contract.DiscrepancyKindDto
import java.nio.file.Path
import java.time.Clock

/** The sums of a daily sales report. */
data class Totals(
    val sales: Long = 0,
    val netCents: Long = 0,
    val taxCents: Long = 0,
    val refundNetCents: Long = 0,
    val refundTaxCents: Long = 0,
    val cashCents: Long = 0,
    val cardCents: Long = 0,
) {
    operator fun plus(other: Totals) = combine(other, Long::plus)

    operator fun minus(other: Totals) = combine(other, Long::minus)

    private fun combine(other: Totals, with: (Long, Long) -> Long) = Totals(
        with(sales, other.sales),
        with(netCents, other.netCents),
        with(taxCents, other.taxCents),
        with(refundNetCents, other.refundNetCents),
        with(refundTaxCents, other.refundTaxCents),
        with(cashCents, other.cashCents),
        with(cardCents, other.cardCents),
    )

    companion object {
        fun of(report: List<DailySalesDto>) = report.fold(Totals()) { sum, day ->
            sum + Totals(
                day.sales,
                day.netCents,
                day.taxCents,
                day.refundNetCents,
                day.refundTaxCents,
                day.cashCents,
                day.cardCents,
            )
        }
    }
}

/** Something that went wrong between people, and that the server should find. */
data class Mistake(val kind: DiscrepancyKindDto, val expectedCents: Long? = null, val actualCents: Long? = null) {
    companion object {
        fun of(found: DiscrepancyDto) = Mistake(found.kind, found.expectedCents, found.actualCents)
    }
}

/** What really happened, added up from the journals on the disks of the tills. */
class Books private constructor(private val sales: List<SaleDto>, private val refunds: List<RefundDto>) {
    val totals: Totals = sales.fold(Totals()) { sum, sale ->
        sum + Totals(
            sales = 1,
            netCents = sale.netCents,
            taxCents = sale.taxCents,
            cashCents = sale.tenders.sum(TenderKindDto.CASH),
            cardCents = sale.tenders.sum(TenderKindDto.CARD),
        )
    } + refunds.fold(Totals()) { sum, refund ->
        sum + Totals(
            refundNetCents = refund.netCents,
            refundTaxCents = refund.taxCents,
            cashCents = -refund.tenders.sum(TenderKindDto.CASH),
            cardCents = -refund.tenders.sum(TenderKindDto.CARD),
        )
    }

    /** By the reference of the processor. */
    val cardPayments: Map<String, Long> =
        sales.flatMap { it.tenders.cards(1) }.toMap() + refunds.flatMap { it.tenders.cards(-1) }

    /** How the points of the members changed, with one point per dollar. */
    fun points(): Map<String, Long> {
        val refundedCents = refunds.groupingBy { it.saleId }.fold(0L) { sum, refund -> sum + refund.netCents }
        return sales.filter { it.memberId != null }.groupingBy { it.memberId.orEmpty() }.fold(0L) { sum, sale ->
            val earned = sale.netCents / 100
            val takenBack = if (sale.netCents == 0L) 0 else earned * (refundedCents[sale.saleId] ?: 0) / sale.netCents
            sum + earned - takenBack - sale.rewardCents
        }
    }

    companion object {
        fun of(journals: List<Path>): Books {
            val entries = journals.flatMap { directory ->
                JournalFile(directory, Clock.systemUTC()).use { it.from(it.firstSeq, Int.MAX_VALUE) }
            }
            return Books(entries.read("SALE"), entries.read("REFUND"))
        }

        private inline fun <reified T> List<JournalEntryDto>.read(kind: String): List<T> =
            filter { it.kind == kind }.map { Json.decodeFromJsonElement(it.content) }

        private fun List<TenderDto>.sum(kind: TenderKindDto) = filter { it.kind == kind }.sumOf { it.amountCents }

        private fun List<TenderDto>.cards(sign: Int) =
            mapNotNull { tender -> tender.card?.let { it.processorRef to sign * tender.amountCents } }
    }
}
