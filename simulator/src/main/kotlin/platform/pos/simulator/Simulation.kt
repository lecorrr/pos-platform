package platform.pos.simulator

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import platform.pos.register.HttpPosServer
import platform.pos.register.enrol
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.time.TimeSource

/**
 * @property days how many days before today the tills work through, as fast as they can
 * @property customers per till and day
 */
data class Plan(
    val stores: Int,
    val tillsPerStore: Int,
    val days: Int,
    val customers: Int,
    val seed: Long = 1,
    val runName: String = "",
)

/**
 * Lets a chain of stores work, and then compares everybody's numbers: the journals of the tills, the reports of the
 * server, and the bank.
 */
class Simulation(
    private val office: Office,
    private val address: String,
    private val directory: Path,
    private val plan: Plan,
    private val say: (String) -> Unit,
) {
    private val random = Random(plan.seed)
    private val today = LocalDate.now(ZoneOffset.UTC)
    private val bank = Bank()

    /** Returns what does not add up. Empty is good. */
    suspend fun run(): List<String> {
        val before = report()
        val tills = openStores()
        val town = Town(bank)
        val crews = tills.map {
            SimulatedTill(it.fileName.toString(), it, town, Random(random.nextLong()))
        }

        say("The stores are open")
        val start = TimeSource.Monotonic.markNow()
        work(crews)
        val duration = start.elapsedNow()
        val served = crews.sumOf { it.served }
        val lost = crews.sumOf { it.lost }
        say("$served customers served and $lost lost in $duration")
        // Numbers agree easily when nothing happens.
        check(served > 4 * lost) { "Most customers should get what they want" }

        val books = Books.of(crews.map { it.directory.resolve("journal") })
        say("The books: ${books.totals}")

        return listOfNotNull(
            difference("The daily report", books.totals, report() - before),
            difference("The card payments", books.cardPayments, bank.payments()),
        )
    }

    private suspend fun report() = Totals.of(office.dailySales(today.minusDays(plan.days + 1L), today.plusDays(1)))

    private fun difference(what: String, expected: Any, actual: Any): String? =
        if (expected == actual) null else "$what should be $expected and are $actual"

    /** Returns the directories of the tills. */
    private suspend fun openStores(): List<Path> {
        val chain = Chain(office)
        val stores = chain.open(plan.stores, plan.runName)
        return stores.flatMapIndexed { storeIndex, store ->
            List(plan.tillsPerStore) { index ->
                val code = office.createTill(store.storeId, "Till ${index + 1}").code
                val till = directory.resolve("till-${storeIndex + 1}-${index + 1}")
                HttpPosServer(address).use { enrol(till, address, code, it) }
                till
            }
        }
    }

    private suspend fun work(crews: List<SimulatedTill>) = coroutineScope {
        crews.map { crew ->
            val days = (plan.days downTo 1).map { customersOf(today.minusDays(it.toLong())) }
            launch(Dispatchers.IO) {
                crew.workThrough(days)
            }
        }.joinAll()
    }

    /** More of them on a Saturday, and around noon and after work. */
    private fun customersOf(day: LocalDate): List<Instant> {
        val busy = when (day.dayOfWeek) {
            DayOfWeek.SATURDAY -> 1.6
            DayOfWeek.SUNDAY -> 1.2
            DayOfWeek.MONDAY -> 0.7
            else -> 0.9
        }
        val opening = day.atTime(9, 0).atZone(ZoneId.of("America/Chicago")).toInstant()
        return List((plan.customers * busy).toInt().coerceAtLeast(1)) {
            val peak = if (random.nextBoolean()) 3.5 else 9.0
            val hours = (peak + random.nextDouble(-3.0, 3.0) * random.nextDouble()).coerceIn(0.0, 11.5)
            opening.plusMillis((hours * 3_600_000).toLong())
        }.sorted()
    }
}
