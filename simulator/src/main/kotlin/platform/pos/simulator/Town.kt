package platform.pos.simulator

import org.HdrHistogram.ConcurrentHistogram
import java.util.concurrent.atomic.LongAdder
import kotlin.math.pow
import kotlin.random.Random
import kotlin.time.Duration

/** @property pointsBefore what the member had when the simulation started */
data class Member(val memberId: String, val phone: String, val pointsBefore: Long)

/** What all tills share: the people, their cards and the receipts in their pockets. */
class Town(val bank: Bank, val members: List<Member>, val acceptsPoints: Boolean) {
    val stopwatch = Stopwatch()
    private val receipts = mutableListOf<String>()

    /** Some things sell a lot better than others. */
    fun favourite(random: Random): String =
        Chain.PRODUCTS[(random.nextDouble().pow(2) * Chain.PRODUCTS.size).toInt()].sku

    fun keepReceipt(code: String): Unit = synchronized(receipts) {
        receipts += code
        if (receipts.size > MAX_RECEIPTS) receipts.removeAt(0)
    }

    /** Everybody comes back once at most, so two tills never refund the same thing at the same time. */
    fun findReceipt(random: Random): String? = synchronized(receipts) {
        if (receipts.isEmpty()) null else receipts.removeAt(random.nextInt(receipts.size))
    }

    private companion object {
        const val MAX_RECEIPTS = 2_000
    }
}

/** How long the server takes to accept what the tills hand over. */
class Stopwatch {
    private val microseconds = ConcurrentHistogram(3)
    private val entries = LongAdder()

    fun record(entries: Int, duration: Duration) {
        microseconds.recordValue(duration.inWholeMicroseconds)
        this.entries.add(entries.toLong())
    }

    override fun toString(): String {
        val (median, high, most) = listOf(50.0, 99.0, 100.0)
            .map { "%.1f ms".format(microseconds.getValueAtPercentile(it) / 1000.0) }
        return "$entries entries in ${microseconds.totalCount} batches: median $median, p99 $high, slowest $most"
    }
}
