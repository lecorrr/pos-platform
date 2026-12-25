package platform.pos.simulator

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap

/** The card processor. It knows what customers really paid, so that the books can be checked against it. */
class Bank {
    /** @property cents below zero for money that was given back */
    data class Payment(val reference: String, val cents: Long, val at: Instant)

    private val payments = ConcurrentHashMap<String, Payment>()

    fun pay(reference: String, cents: Long, at: Instant) {
        payments[reference] = Payment(reference, cents, at)
    }

    fun cancel(reference: String) {
        payments -= reference
    }

    fun payments(): Map<String, Long> = payments.values.associate { it.reference to it.cents }

    /** What it pays out: everything of a day on the next day, but not later than today. */
    fun payouts(today: LocalDate): Map<LocalDate, List<Payment>> = payments.values
        .sortedWith(compareBy({ it.at }, { it.reference }))
        .groupBy { minOf(LocalDate.ofInstant(it.at, ZoneOffset.UTC).plusDays(1), today) }
        .toSortedMap()

    companion object {
        /** One day as the file that the merchant downloads from the processor. */
        fun settlementFile(day: LocalDate, payments: List<Payment>): String = buildString {
            appendLine("processor_ref,settled_on,amount,fee")
            for (payment in payments) {
                val fee = if (payment.cents > 0) FIXED_FEE_CENTS + payment.cents * FEE_BASIS_POINTS / 10_000 else 0
                appendLine("${payment.reference},$day,${dollars(payment.cents)},${dollars(fee)}")
            }
        }

        private const val FIXED_FEE_CENTS = 10L
        private const val FEE_BASIS_POINTS = 260L

        private fun dollars(cents: Long) = BigDecimal.valueOf(cents, 2).toPlainString()
    }
}
