package platform.pos.simulator

import java.time.Instant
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
}
