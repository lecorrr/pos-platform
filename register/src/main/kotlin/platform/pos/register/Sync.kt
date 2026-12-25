package platform.pos.register

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.pos.register.contract.RegisterStateDto
import java.io.IOException
import java.time.Clock
import java.time.Instant
import kotlin.math.min
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import java.time.Duration as JavaDuration

/** Hands the journal to the server and brings back new prices, whenever there is a network. */
class Sync(
    private val journal: JournalFile,
    private val shop: Stored<RegisterStateDto>,
    private val prices: Stored<Prices>,
    private val server: PosServer,
    private val clock: Clock,
    private val disk: CoroutineDispatcher,
    private val random: Random = Random.Default,
) {
    /** @property waiting see [Sync.waiting] */
    sealed interface Status {
        val waiting: Long

        data class Online(override val waiting: Long, val at: Instant) : Status

        /** Nothing to worry about for hours. */
        data class Offline(override val waiting: Long, val since: Instant, val reason: String) : Status

        /** Trying again does not help. Somebody has to look at it. */
        data class NeedsHelp(override val waiting: Long, val problem: String) : Status
    }

    private class Stuck(problem: String) : RuntimeException(problem)

    private val oneAtATime = Mutex()
    private val news = Channel<Unit>(Channel.CONFLATED)
    private val mutableStatus = MutableStateFlow<Status>(Status.Offline(waiting(), clock.instant(), "Just started"))
    val status: StateFlow<Status> = mutableStatus.asStateFlow()

    /** How many entries the server does not have yet, as far as we know. */
    fun waiting(): Long = journal.lastSeq - shop.value.lastSeq

    /** There is a new entry. The next round starts now and not at the end of the interval. */
    fun wake() {
        news.trySend(Unit)
    }

    /** Runs until it is cancelled. */
    suspend fun run() {
        var failures = 0
        while (true) {
            if (round() is Status.Offline) {
                delay(pause(failures++))
            } else {
                failures = 0
                withTimeoutOrNull(INTERVAL) { news.receive() }
            }
        }
    }

    /**
     * Longer after each failure, and never the same for two tills. When a server comes back, a thousand tills must not
     * knock at the same second.
     */
    private fun pause(failures: Int): Duration {
        val longest = min(1L shl min(failures, 10), MAX_PAUSE.inWholeSeconds)
        return longest.seconds * random.nextDouble(from = 0.5, until = 1.0)
    }

    /** Once: everything that is waiting, and the prices. */
    suspend fun round(): Status = oneAtATime.withLock {
        withContext(disk) {
            attempt().also { mutableStatus.value = it }
        }
    }

    private suspend fun attempt(): Status = try {
        shop.replace(server.state())
        handOver()
        if (prices.value.version != shop.value.priceBookVersion) {
            prices.replace(prices.value.with(server.priceBook(prices.value.version)))
        }
        journal.forget(KEEP, shop.value.lastSeq)
        Status.Online(waiting(), clock.instant())
    } catch (failure: Unreachable) {
        offline(failure.message.orEmpty())
    } catch (refusal: Refused) {
        when (refusal.code) {
            // It was restored from a backup a moment ago. The next round asks it again where it stands.
            "journal-gap" -> offline(refusal.detail)

            "not-signed-in" -> Status.NeedsHelp(waiting(), "This till was locked out. Enrol it with a new code.")

            "journal-fork" -> Status.NeedsHelp(
                waiting(),
                "Another till uses the identity of this one. ${refusal.detail}",
            )

            else -> Status.NeedsHelp(waiting(), refusal.message.orEmpty())
        }
    } catch (stuck: Stuck) {
        Status.NeedsHelp(waiting(), stuck.message.orEmpty())
    } catch (failure: IOException) {
        Status.NeedsHelp(waiting(), "The disk of this till has a problem: ${failure.message}")
    }

    private fun offline(reason: String): Status {
        val before = status.value
        val since = if (before is Status.Offline) before.since else clock.instant()
        return Status.Offline(waiting(), since, reason)
    }

    private suspend fun handOver() {
        val serverHas = shop.value.lastSeq
        if (serverHas > journal.lastSeq) {
            throw Stuck(
                "The server has entry $serverHas and this till only ${journal.lastSeq}. Its disk is an old copy.",
            )
        }
        if (serverHas + 1 < journal.firstSeq) {
            throw Stuck("The server needs entry ${serverHas + 1}, and this till starts at ${journal.firstSeq}.")
        }
        while (waiting() > 0) {
            val batch = journal.from(shop.value.lastSeq + 1, MAX_ENTRIES, MAX_BYTES)
            val lastSeq = server.append(batch).lastSeq
            if (lastSeq < batch.last().seq) throw Stuck("The server took entries and does not have them.")
            shop.replace(shop.value.copy(lastSeq = lastSeq))
        }
    }

    private companion object {
        val INTERVAL = 30.seconds
        val MAX_PAUSE = 1.minutes

        /** The limit of the contract. */
        const val MAX_ENTRIES = 200

        /** The server takes 4 MB. */
        const val MAX_BYTES = 2 * 1024 * 1024

        /** Longer than RDS keeps backups, which is 35 days at most. */
        val KEEP: JavaDuration = JavaDuration.ofDays(90)
    }
}
