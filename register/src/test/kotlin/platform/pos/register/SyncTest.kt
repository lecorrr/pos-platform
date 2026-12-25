package platform.pos.register

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import platform.pos.register.contract.RegisterStateDto
import java.nio.file.Path
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SyncTest {
    @TempDir
    private lateinit var directory: Path
    private val clock = MovableClock()
    private val server = FakeServer()
    private lateinit var journal: JournalFile
    private lateinit var prices: Stored<Prices>

    private fun TestScope.start(lastSeq: Long = 0, seed: Int = 1): Sync {
        JournalFile.create(directory.resolve("journal"), lastSeq)
        journal = JournalFile(directory.resolve("journal"), clock)
        prices = Stored(directory.resolve("prices.json"), Prices.serializer()) { Prices() }
        val shop = Stored(directory.resolve("shop.json"), RegisterStateDto.serializer()) { server.state }
        return Sync(journal, shop, prices, server, clock, StandardTestDispatcher(testScheduler), Random(seed))
    }

    @AfterEach
    fun stop() = journal.close()

    private fun write(count: Int) = repeat(count) { journal.append("NOTE", JsonObject(emptyMap())) }

    @Test
    fun `it hands over everything in order, and brings the prices`() = runTest {
        val sync = start()
        write(450)

        assertThat(sync.round()).isEqualTo(Sync.Status.Online(0, clock.now))

        assertThat(server.journal.map { it.seq }).isEqualTo((1L..450L).toList())
        assertThat(server.batches).isEqualTo(3)
        assertThat(prices.value.version).isEqualTo(3)
        assertThat(prices.value.products.values.map { it.sku }).containsExactly("MUG", "TEA")

        val before = server.calls
        sync.round()
        assertThat(server.calls - before).describedAs("with nothing new, one question is enough").isEqualTo(1)
    }

    @Test
    fun `an answer that got lost doubles nothing`() = runTest {
        val sync = start()
        write(3)
        // The question where the till stands gets through, the entries too, and then the line is cut.
        server.troubles += listOf(null, FakeServer.Trouble.ANSWER_LOST)

        val status = sync.round()

        assertThat(status).isInstanceOf(Sync.Status.Offline::class.java)
        assertThat(status.waiting).describedAs("as far as the till knows").isEqualTo(3)
        assertThat(server.journal).hasSize(3)
        write(1)
        assertThat(sync.round().waiting).isZero()
        assertThat(server.journal.map { it.seq }).containsExactly(1L, 2L, 3L, 4L)
    }

    @Test
    fun `a server that was restored from a backup gets again what it lost`() = runTest {
        val sync = start()
        write(10)
        sync.round()
        val complete = server.journal.toList()

        server.journal.subList(4, 10).clear()
        write(1)
        sync.round()

        assertThat(server.journal.map { it.seq }).isEqualTo((1L..11L).toList())
        assertThat(server.journal.take(10)).isEqualTo(complete)
    }

    @Test
    fun `it says when a person is needed`() = runTest {
        val sync = start()
        write(1)
        server.refusal = Refused(401, "not-signed-in", "Who are you?")
        assertThat((sync.round() as Sync.Status.NeedsHelp).problem).contains("locked out")
        server.refusal = Refused(409, "journal-fork", "Entry 1 is another one")
        assertThat((sync.round() as Sync.Status.NeedsHelp).problem).contains("Another till", "Entry 1")
        server.refusal = null

        server.state = server.state.copy(lastSeq = 5)
        val problem = sync.round() as Sync.Status.NeedsHelp
        assertThat(problem.problem).contains("entry 5", "only 1", "old copy")
        assertThat(server.journal).isEmpty()
    }

    @Test
    fun `entries that were deleted here cannot be handed over again`() = runTest {
        val sync = start(lastSeq = 57)
        server.state = server.state.copy(lastSeq = 50)

        assertThat((sync.round() as Sync.Status.NeedsHelp).problem).contains("entry 51", "starts at 58")
    }

    @Test
    fun `an entry leaves at once when there is a network`() = runTest {
        val sync = start()
        val running = launch { sync.run() }
        runCurrent()

        write(1)
        sync.wake()
        runCurrent()

        assertThat(server.journal).hasSize(1)
        assertThat(currentTime).isZero()
        val before = server.calls
        advanceTimeBy(5.minutes)
        assertThat(server.calls - before).describedAs("quiet for 5 minutes").isBetween(9, 10)
        running.cancel()
    }

    @Test
    fun `without a network it asks less and less often, and never in step with other tills`() = runTest {
        val sync = start()
        server.isDown = true
        val running = launch { sync.run() }
        advanceTimeBy(10.minutes)

        // At most 1, 2, 4, 8, 16, 32 and then 60 seconds, and at least half of that.
        assertThat(server.calls).isBetween(5 + 10 * 60 / 60, 7 + 10 * 60 / 30)
        val offline = sync.status.value as Sync.Status.Offline
        assertThat(offline.since).isEqualTo(clock.now)

        server.isDown = false
        advanceTimeBy(61.seconds)
        assertThat(sync.status.value).isInstanceOf(Sync.Status.Online::class.java)
        running.cancel()
    }
}
