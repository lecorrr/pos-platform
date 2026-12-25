package platform.pos.simulator

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import platform.pos.register.HttpPosServer
import platform.pos.register.Refused
import platform.pos.register.accessOf
import platform.pos.register.enrol
import platform.pos.simulator.contract.DiscrepancyKindDto
import platform.pos.simulator.contract.SettlementStateDto
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * @property days how many days before today the tills work through, as fast as they can
 * @property customers per till and day
 * @property liveFor how long they work in the present after that
 * @property pause between two customers in the present, on average
 * @property mistakes whether people make some, which the server should find
 * @property isCalm nobody changes a price or pays with points, the two things that a till cannot tell the server again
 *     after a restore from a backup
 */
data class Plan(
    val stores: Int,
    val tillsPerStore: Int,
    val days: Int,
    val customers: Int,
    val liveFor: Duration = Duration.ZERO,
    val pause: Duration = Duration.ZERO,
    val troubles: Troubles = Troubles.NONE,
    val mistakes: Boolean = false,
    val isCalm: Boolean = false,
    val seed: Long = 1,
    val runName: String = "",
)

/**
 * Lets a chain of stores work, and then compares everybody's numbers: the journals of the tills, the reports of the
 * server, the bank, and the points of the members.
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
        val knownDiscrepancies = office.openDiscrepancies().map { it.discrepancyId }.toSet()
        val tills = openStores()
        val town = Town(bank, signUpMembers(tills.first()), acceptsPoints = !plan.isCalm)
        val crews = tills.map {
            SimulatedTill(it.fileName.toString(), it, town, plan.troubles, Random(random.nextLong()))
        }

        say("The stores are open")
        val start = TimeSource.Monotonic.markNow()
        work(crews)
        val duration = start.elapsedNow()
        val served = crews.sumOf { it.served }
        val lost = crews.sumOf { it.lost }
        say("$served customers served and $lost lost in $duration, ${crews.sumOf { it.powerCuts }} power cuts")
        say("The server took ${town.stopwatch}")
        // Numbers agree easily when nothing happens.
        check(served > 4 * lost) { "Most customers should get what they want" }

        val mistakes = crews.flatMap { it.miscounted }
            .map { Mistake(DiscrepancyKindDto.DRAWER_DIFFERS, it.expectedCents, it.countedCents) }
            .plus(settle())
        val books = Books.of(crews.map { it.directory.resolve("journal") })
        val found = office.openDiscrepancies().filter { it.discrepancyId !in knownDiscrepancies }.map(Mistake::of)
        say("The books: ${books.totals}")
        say("${mistakes.size} mistakes were made, ${found.size} were found")

        return listOfNotNull(
            difference("The daily report", books.totals, report() - before),
            difference("The card payments", books.cardPayments, bank.payments()),
            difference(
                "The points",
                pointsBy(books, town.members),
                pointsAtTheServer(crews.first().directory, town.members),
            ),
            difference("The mistakes", mistakes.groupingBy { it }.eachCount(), found.groupingBy { it }.eachCount()),
        )
    }

    private suspend fun report() = Totals.of(office.dailySales(today.minusDays(plan.days + 1L), today.plusDays(1)))

    private fun difference(what: String, expected: Any, actual: Any): String? =
        if (expected == actual) null else "$what should be $expected and are $actual"

    /** Returns the directories of the tills. */
    private suspend fun openStores(): List<Path> {
        val chain = Chain(office, random)
        val stores = chain.open(plan.stores, plan.runName)
        chain.startPromotions()
        return stores.flatMapIndexed { storeIndex, store ->
            List(plan.tillsPerStore) { index ->
                val code = office.createTill(store.storeId, "Till ${index + 1}").code
                val till = directory.resolve("till-${storeIndex + 1}-${index + 1}")
                HttpPosServer(address).use { server -> retrying { enrol(till, address, code, server) } }
                till
            }
        }
    }

    private suspend fun signUpMembers(till: Path): List<Member> = atTheServer(till) { server ->
        MEMBER_NAMES.mapIndexed { index, name ->
            // Numbers from 555-0100 to 555-0199 belong to nobody.
            val phone = "+1${AREA_CODES[index % AREA_CODES.size]}55501%02d".format(index)
            val member = retrying {
                try {
                    server.join(phone, name)
                } catch (_: Refused) {
                    server.member(phone)
                }
            }
            Member(member.memberId, phone, member.points)
        }
    }

    private suspend fun <T> atTheServer(till: Path, ask: suspend (HttpPosServer) -> T): T =
        HttpPosServer(address, checkNotNull(accessOf(till)).token).use { ask(it) }

    private suspend fun work(crews: List<SimulatedTill>) = coroutineScope {
        val ownersRandom = Random(random.nextLong())
        val owner = launch { if (!plan.isCalm) Chain(office, ownersRandom).keepChangingPrices(2.seconds) }
        crews.map { crew ->
            val days = (plan.days downTo 1).map { customersOf(today.minusDays(it.toLong())) }
            launch(Dispatchers.IO) {
                crew.workThrough(days, plan.mistakes)
                if (plan.liveFor.isPositive()) crew.workNow(plan.liveFor, plan.pause)
            }
        }.joinAll()
        owner.cancel()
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

    /** Uploads the files of the card processor. Returns the mistakes in them. */
    private suspend fun settle(): List<Mistake> {
        val payouts = bank.payouts(today)
        val mistakes = mutableListOf<Mistake>()
        payouts.entries.forEachIndexed { index, (day, payments) ->
            val lines = payments.toMutableList()
            if (plan.mistakes) mistakes += spoil(lines, index, payouts.keys.last())
            val settlement = office.settle("payout-$day.csv", Bank.settlementFile(day, lines))
            check(settlement.state == SettlementStateDto.IMPORTED) { "$day was refused: ${settlement.rejection}" }
        }
        return mistakes
    }

    /** Changes the file of a day a little, on three different days. */
    private fun spoil(lines: MutableList<Bank.Payment>, index: Int, lastDay: LocalDate): List<Mistake> {
        // The first ones of a day in UTC are from the evening before in the store.
        val payment = lines.last()
        val day = LocalDate.ofInstant(payment.at, ZoneOffset.UTC)
        return when {
            index == 1 && day <= lastDay.minusDays(5) -> {
                lines -= payment
                listOf(Mistake(DiscrepancyKindDto.NOT_SETTLED, expectedCents = payment.cents))
            }

            index == 2 -> {
                lines[lines.lastIndex] = payment.copy(cents = payment.cents - 1_00)
                listOf(Mistake(DiscrepancyKindDto.CARD_AMOUNT_DIFFERS, payment.cents, payment.cents - 1_00))
            }

            index == 3 -> {
                // The name of a run may have any characters, a reference only these.
                val reference = "ghost ${plan.runName} $day".replace(Regex("[^A-Za-z0-9]+"), "-")
                lines += Bank.Payment(reference, 42_00, payment.at)
                listOf(Mistake(DiscrepancyKindDto.PAID_WITHOUT_SALE, actualCents = 42_00))
            }

            else -> emptyList()
        }
    }

    private fun pointsBy(books: Books, members: List<Member>): Map<String, Long> {
        val changes = books.points()
        return members.associate { it.phone to it.pointsBefore + (changes[it.memberId] ?: 0) }
    }

    private suspend fun pointsAtTheServer(till: Path, members: List<Member>): Map<String, Long> =
        atTheServer(till) { server ->
            members.associate { it.phone to retrying { server.member(it.phone).points } }
        }

    private companion object {
        val AREA_CODES = listOf(212, 347, 646, 718, 917)
        val MEMBER_NAMES = listOf(
            "Harper", "Ezra", "Luna", "Miles", "Ivy", "Theo", "Nora", "Jude", "Cora", "Felix", "Iris", "Owen", "Ruth",
            "Hugo", "Elsa", "Dean", "June", "Cole", "Vera", "Finn",
        )
    }
}
