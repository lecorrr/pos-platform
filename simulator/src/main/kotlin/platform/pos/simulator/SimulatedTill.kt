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
import platform.pos.register.Sync
import platform.pos.register.Till
import platform.pos.register.accessOf
import platform.pos.register.contract.CardPaymentDto
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

/** What the people around one till do. */
class SimulatedTill(val name: String, val directory: Path, private val town: Town, private val random: Random) {
    /** One customer after the other. The clock of a till in the past stands still while it serves somebody. */
    private class TillClock(var now: Instant? = null) : Clock() {
        override fun instant(): Instant = now ?: Instant.now()

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = throw UnsupportedOperationException()
    }

    private val clock = TillClock()

    var served = 0
        private set
    var lost = 0
        private set

    /** The till while it is on. */
    private inner class Running(val scope: CoroutineScope) {
        private val access = checkNotNull(accessOf(directory))
        private val http = HttpPosServer(access.address, access.token, clock)
        private lateinit var syncing: Job
        lateinit var till: Till
            private set

        suspend fun start(): Running {
            till = Till.open(directory, http, Terminal(), clock)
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

        private inner class Terminal : CardTerminal {
            private suspend fun pay(reference: String, cents: Long): CardTerminal.Answer {
                if (random.nextInt(50) == 0) return CardTerminal.Answer.Declined("insufficient funds")
                town.bank.pay(reference, cents, clock.instant())
                return CardTerminal.Answer.Approved(CardPaymentDto(reference, BRANDS.random(random), "4242"))
            }

            override suspend fun charge(reference: String, amountCents: Long) = pay(reference, amountCents)

            override suspend fun payBack(reference: String, amountCents: Long) = pay(reference, -amountCents)

            override suspend fun cancel(reference: String) {
                town.bank.cancel(reference)
            }
        }
    }

    /**
     * Works through one day after the other, as fast as it can.
     *
     * @param days when customers come, by day
     */
    suspend fun workThrough(days: List<List<Instant>>) = coroutineScope {
        val running = Running(this).start()
        for (customers in days) {
            clock.now = customers.first().minusSeconds(600)
            running.openShift()
            for (customer in customers) {
                clock.now = customer
                running.serve()
            }
            clock.now = customers.last().plusSeconds(600)
            running.closeShift()
        }
        running.handOverTheRest()
    }

    private suspend fun Running.openShift() {
        if (till.shift == null) till.openShift(CASHIERS.random(random), 150_00)
    }

    private suspend fun Running.closeShift() {
        val shift = till.shift ?: return
        till.closeShift(shift.cashCents)
    }

    private suspend fun Running.serve() {
        try {
            if (random.nextInt(25) == 0) refund() else sell()
            served++
        } catch (_: NotPossible) {
            // A declined card. The customer leaves.
            lost++
        }
    }

    private suspend fun Running.sell() {
        val cart = till.newCart()
        repeat(random.nextInt(1, 6)) { cart.add(town.favourite(random), QUANTITIES.random(random)) }
        val member = town.members.randomOrNull(random).takeIf { random.nextInt(3) == 0 }
        val loyalty = member?.let {
            val points = if (random.nextInt(4) == 0) till.member(it.phone).points else 0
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

    /** The stores close when the server has everything. */
    private suspend fun Running.handOverTheRest() {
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
