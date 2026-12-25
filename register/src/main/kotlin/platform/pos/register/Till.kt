package platform.pos.register

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import platform.pos.pricing.Pricing
import platform.pos.register.contract.CashMovedDto
import platform.pos.register.contract.RegisterStateDto
import platform.pos.register.contract.ShiftClosedDto
import platform.pos.register.contract.ShiftOpenedDto
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.util.UUID
import kotlin.math.absoluteValue

/** The cashier has to do something else. The message says what is wrong. */
class NotPossible(message: String) : RuntimeException(message)

/**
 * What a cashier does. It all works without a network.
 *
 * Use [open].
 */
class Till private constructor(
    directory: TillDirectory,
    server: PosServer,
    clock: Clock,
    private val disk: CoroutineDispatcher,
) : AutoCloseable {
    private val shop =
        Stored(directory.shop, RegisterStateDto.serializer()) { throw NotPossible("Enrol this till first") }
    private val pricesOnDisk = Stored(directory.prices, Prices.serializer()) { Prices() }

    @Volatile
    private var ledger = Ledger()
    private val journal = JournalFile(directory.journal, clock) { ledger = ledger.after(it) }
    private val oneAtATime = Mutex()

    val sync = Sync(journal, shop, pricesOnDisk, server, clock, disk)
    val settings: RegisterStateDto get() = shop.value
    val prices: Prices get() = pricesOnDisk.value
    val shift: OpenShift? get() = ledger.shift

    override fun close() = journal.close()

    /** Everything that changes something goes through here, one after the other. */
    private suspend fun <T> change(action: suspend () -> T): T = oneAtATime.withLock {
        withContext(disk) { action() }
    }

    suspend fun openShift(cashier: String, floatCents: Long): Unit = change {
        ledger.shift?.let { throw NotPossible("${it.cashier} has not closed the shift yet") }
        if (cashier.isBlank() || cashier.length > MAX_NAME) throw NotPossible("A name has 1 to $MAX_NAME characters")
        write(Kinds.SHIFT_OPENED, ShiftOpenedDto(newId(), cashier, requireCash(floatCents)))
    }

    /** @param amountCents below zero when money leaves the drawer */
    suspend fun moveCash(amountCents: Long, reason: String): Unit = change {
        val shift = needShift()
        if (reason.isBlank() || reason.length > MAX_REASON) {
            throw NotPossible("Say why, in at most $MAX_REASON characters")
        }
        requireCash(amountCents.absoluteValue)
        if (amountCents < 0) shift.requireInDrawer(-amountCents)
        write(Kinds.CASH_MOVED, CashMovedDto(shift.shiftId, shift.cashier, amountCents, reason))
    }

    /** Returns by how much the drawer is off. Below zero, money is missing. */
    suspend fun closeShift(countedCents: Long): Long = change {
        val shift = needShift()
        write(Kinds.SHIFT_CLOSED, ShiftClosedDto(shift.shiftId, shift.cashier, requireCash(countedCents)))
        countedCents - shift.cashCents
    }

    private fun needShift(): OpenShift = ledger.shift ?: throw NotPossible("Open a shift first")

    private fun requireCash(cents: Long): Long {
        if (cents !in 0..Pricing.MAX_CART_CENTS) throw NotPossible("${dollars(cents)} do not fit into a drawer")
        return cents
    }

    /** Whoever brings money from elsewhere has to put it into the drawer first, or nobody could count it later. */
    private fun OpenShift.requireInDrawer(cents: Long) {
        if (cents > cashCents) throw NotPossible("There are only ${dollars(cashCents)} in the drawer")
    }

    /** Returns the time of the entry. */
    private inline fun <reified T> write(kind: String, content: T): Instant {
        val entry = journal.append(kind, Json.encodeToJsonElement(content).jsonObject)
        ledger = ledger.after(entry)
        sync.wake()
        return Instant.parse(entry.occurredAt)
    }

    private fun newId() = UUID.randomUUID().toString()

    companion object {
        /** Limits of the contract. */
        private const val MAX_NAME = 60
        private const val MAX_REASON = 200

        /** @param disk where to run what blocks, such as writing to the disk */
        fun open(
            directory: Path,
            server: PosServer,
            clock: Clock = Clock.systemUTC(),
            disk: CoroutineDispatcher = Dispatchers.IO,
        ): Till {
            if (accessOf(directory) == null) throw NotPossible("Enrol this till first")
            return Till(TillDirectory(directory), server, clock, disk)
        }
    }
}
