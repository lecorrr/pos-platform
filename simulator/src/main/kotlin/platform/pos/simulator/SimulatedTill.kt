package platform.pos.simulator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.pos.register.CardTerminal
import platform.pos.register.HttpPosServer
import platform.pos.register.Loyalty
import platform.pos.register.NotPossible
import platform.pos.register.PayWith
import platform.pos.register.PosServer
import platform.pos.register.Sync
import platform.pos.register.Till
import platform.pos.register.Unreachable
import platform.pos.register.accessOf
import platform.pos.register.contract.CardPaymentDto
import platform.pos.register.contract.JournalEntryDto
import platform.pos.register.contract.JournalReceiptDto
import java.io.IOException
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.copyToRecursively
import kotlin.io.path.deleteRecursively
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/** How often something goes wrong: 0.1 is every tenth time. */
data class Troubles(
    /** The network goes away for a few customers. */
    val outage: Double = 0.0,
    /** A single request or its answer gets lost. */
    val lostMessage: Double = 0.0,
    /** The terminal's cable is loose. */
    val lostPayment: Double = 0.0,
    /** Somebody pulls the plug, at the worst moment. */
    val powerCut: Double = 0.0,
) {
    companion object {
        val NONE = Troubles()
        val MANY = Troubles(outage = 0.04, lostMessage = 0.05, lostPayment = 0.05, powerCut = 0.01)
    }
}

/** What the people around one till do. */
@OptIn(ExperimentalPathApi::class)
class SimulatedTill(
    val name: String,
    directory: Path,
    private val town: Town,
    private val troubles: Troubles,
    private val random: Random,
) {
    private class PowerCut : RuntimeException("The power is gone")

    /** One customer after the other. The clock of a till in the past stands still while it serves somebody. */
    private class TillClock(var now: Instant? = null) : Clock() {
        override fun instant(): Instant = now ?: Instant.now()

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
    }

    private val clock = TillClock()
    private var customersWithoutNetwork = 0

    /** What was counted at the end of a shift, where it was not what should have been there. */
    val miscounted = mutableListOf<Miscounted>()

    data class Miscounted(val expectedCents: Long, val countedCents: Long)

    var served = 0
        private set
    var lost = 0
        private set
    var powerCuts = 0
        private set

    /** Where the till keeps its things. It moves at every power cut. */
    var directory: Path = directory
        private set

    /** Everything from one start of the till to the next power cut. */
    private inner class Running(val scope: CoroutineScope) {
        val home = directory
        private val access = checkNotNull(accessOf(home))
        private val http = HttpPosServer(access.address, access.token, clock)
        private lateinit var syncing: Job
        lateinit var till: Till
            private set

        @Volatile
        private var hasPower = true

        suspend fun start(): Running {
            till = Till.open(home, Network(), Terminal(), clock)
            // Nobody opens a store with a till that has never seen a price.
            while (till.prices.version == 0L) till.sync.round()
            syncing = scope.launch { till.sync.run() }
            return this
        }

        suspend fun stop() {
            syncing.cancelAndJoin()
            till.close()
            http.close()
        }

        /** What is on the disk at this moment is all that the till has when it starts again. */
        suspend fun maybeCutPower() {
            if (random.nextDouble() >= troubles.powerCut) return
            hasPower = false
            syncing.cancelAndJoin()
            directory = home.resolveSibling("$name-${++powerCuts}")
            home.copyToRecursively(directory, followLinks = false)
            throw PowerCut()
        }

        /** The way to the server. A message can get lost, and so can its answer. */
        private inner class Network : PosServer by http {
            // Two coroutines use the network, and a Random is for one.
            private val random = Random(this@SimulatedTill.random.nextLong())

            private suspend fun <T> cross(request: suspend PosServer.() -> T): T {
                if (!hasPower || customersWithoutNetwork > 0) throw Unreachable("No network")
                if (random.nextDouble() < troubles.lostMessage / 2) throw Unreachable("The request got lost")
                val answer = http.request()
                if (random.nextDouble() < troubles.lostMessage / 2) throw Unreachable("The answer got lost")
                return answer
            }

            override suspend fun state() = cross { state() }

            override suspend fun priceBook(since: Long) = cross { priceBook(since) }

            override suspend fun append(entries: List<JournalEntryDto>): JournalReceiptDto = cross {
                val start = TimeSource.Monotonic.markNow()
                append(entries).also { town.stopwatch.record(entries.size, start.elapsedNow()) }
            }

            override suspend fun saleByReceipt(receiptToken: String) = cross { saleByReceipt(receiptToken) }

            override suspend fun member(phone: String) = cross { member(phone) }

            override suspend fun redeem(redemptionId: String, memberId: String, points: Long) =
                cross { redeem(redemptionId, memberId, points) }.also { maybeCutPower() }
        }

        private inner class Terminal : CardTerminal {
            private suspend fun pay(reference: String, cents: Long): CardTerminal.Answer {
                if (!hasPower) throw IOException("No power")
                if (random.nextInt(50) == 0) return CardTerminal.Answer.Declined("insufficient funds")
                town.bank.pay(reference, cents, clock.instant())
                maybeCutPower()
                if (random.nextDouble() < troubles.lostPayment) throw IOException("The cable is loose")
                return CardTerminal.Answer.Approved(CardPaymentDto(reference, BRANDS.random(random), "4242"))
            }

            override suspend fun charge(reference: String, amountCents: Long) = pay(reference, amountCents)

            override suspend fun payBack(reference: String, amountCents: Long) = pay(reference, -amountCents)

            override suspend fun cancel(reference: String) {
                if (!hasPower || random.nextDouble() < troubles.lostPayment) throw IOException("No answer")
                town.bank.cancel(reference)
            }
        }
    }

    /**
     * Works through one day after the other, as fast as it can.
     *
     * @param days when customers come, by day
     * @param mistakes whether the cashier miscounts the drawer now and then
     */
    suspend fun workThrough(days: List<List<Instant>>, mistakes: Boolean) = coroutineScope {
        var running = Running(this).start()
        for (customers in days) {
            clock.now = customers.first().minusSeconds(600)
            running = running.surviving { openShift() }
            for (customer in customers) {
                clock.now = customer
                running = running.surviving { serve() }
            }
            clock.now = customers.last().plusSeconds(600)
            running = running.surviving { closeShift(isMistaken = mistakes && random.nextInt(8) == 0) }
        }
        running.handOverTheRest()
    }

    /** Works in the present until the time is over. */
    suspend fun workNow(duration: Duration, pause: Duration) = coroutineScope {
        clock.now = null
        val end = TimeSource.Monotonic.markNow() + duration
        var running = Running(this).start()
        running = running.surviving { openShift() }
        while (end.hasNotPassedNow()) {
            running = running.surviving { serve() }
            if (pause.isPositive()) delay(pause * random.nextDouble(until = 2.0))
        }
        running = running.surviving { closeShift(isMistaken = false) }
        running.handOverTheRest()
    }

    /** Runs a step, and starts the till again when the power fails. Returns what is running then. */
    private suspend fun Running.surviving(step: suspend Running.() -> Unit): Running = try {
        step()
        this
    } catch (_: PowerCut) {
        stop()
        home.deleteRecursively()
        Running(scope).start().surviving(step)
    }

    private suspend fun Running.openShift() {
        if (till.shift == null) till.openShift(CASHIERS.random(random), 150_00)
    }

    private suspend fun Running.closeShift(isMistaken: Boolean) {
        val shift = till.shift ?: return
        val counted = shift.cashCents - if (isMistaken) minOf(shift.cashCents, random.nextLong(5_00, 25_00)) else 0
        till.closeShift(counted)
        if (counted != shift.cashCents) miscounted += Miscounted(shift.cashCents, counted)
    }

    private suspend fun Running.serve() {
        if (customersWithoutNetwork > 0) {
            customersWithoutNetwork--
        } else if (random.nextDouble() < troubles.outage) {
            customersWithoutNetwork = random.nextInt(1, 15)
        }
        maybeCutPower()
        try {
            if (random.nextInt(25) == 0) refund() else sell()
            served++
        } catch (_: NotPossible) {
            // A declined card, or no network for something that needs it. The customer leaves.
            lost++
        }
    }

    private suspend fun Running.sell() {
        val cart = till.newCart()
        repeat(random.nextInt(1, 6)) { cart.add(town.favourite(random), QUANTITIES.random(random)) }
        val member = town.members.randomOrNull(random).takeIf { random.nextInt(3) == 0 }
        val loyalty = member?.let {
            val points = if (random.nextInt(4) == 0 && town.acceptsPoints) till.member(it.phone).points else 0
            Loyalty(it.memberId, spendPoints = points)
        }
        val payWith = if (random.nextInt(100) < 70) {
            PayWith.Card
        } else {
            // From $20 up in notes
            val total = cart.price().totalCents() + 4
            PayWith.Cash(givenCents = (total + 19_99) / 20_00 * 20_00)
        }
        town.keepReceipt(till.sell(cart, payWith, loyalty).code)
    }

    private suspend fun Running.refund() {
        val code = town.findReceipt(random) ?: throw NotPossible("Nobody has bought anything yet")
        val line = till.findSale(code).lines.random(random)
        val quantity = random.nextInt(1, line.quantity + 1)
        till.refund(code, mapOf(line.lineNo to quantity), if (random.nextBoolean()) PayWith.Card else PayWith.Cash())
    }

    /** In the evening the network is fine again. */
    private suspend fun Running.handOverTheRest() {
        customersWithoutNetwork = 0
        val end = TimeSource.Monotonic.markNow() + 2.minutes
        while (true) {
            val status = till.sync.round()
            if (status is Sync.Status.Online && status.waiting == 0L) break
            check(end.hasNotPassedNow()) { "$name still has something to hand over: $status" }
            check(status !is Sync.Status.NeedsHelp) { "$name needs help: $status" }
            delay(100.milliseconds)
        }
        stop()
    }

    private companion object {
        val CASHIERS = listOf("Mia", "Noah", "Ava", "Leo", "Zoe", "Sam")
        val BRANDS = listOf("visa", "mastercard", "amex", "discover")
        val QUANTITIES = listOf(1, 1, 1, 1, 2, 2, 3)
    }
}
