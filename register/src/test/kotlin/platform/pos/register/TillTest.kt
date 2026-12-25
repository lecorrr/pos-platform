package platform.pos.register

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import platform.pos.register.contract.ShiftClosedDto
import java.nio.file.Path

class TillTest {
    @TempDir
    private lateinit var directory: Path
    private val clock = MovableClock()
    private val server = FakeServer()
    private lateinit var till: Till

    @BeforeEach
    fun start() = runBlocking {
        enrol(directory, "https://pos.example.com", "K7QF-42MD-XW3A", server)
        till = open()
        till.sync.round()
        till.openShift("Mia", 100_00)
    }

    @AfterEach
    fun stop() = till.close()

    private fun open() = Till.open(directory, server, clock, Dispatchers.Unconfined)

    /** As if somebody had pulled the plug and started the till again. */
    private suspend fun restart() {
        till.close()
        till = open()
    }

    private suspend fun refusal(action: suspend () -> Unit): String =
        assertThrows<NotPossible> { runBlocking { action() } }.message.orEmpty()

    @Test
    fun `what makes no sense is refused, and nothing is written`() = runBlocking<Unit> {
        val before = server.also { till.sync.round() }.journal.size

        assertThat(refusal { till.openShift("Max", 0) }).contains("Mia has not closed")
        assertThat(refusal { till.moveCash(5, " ") }).contains("Say why")
        assertThat(refusal { till.closeShift(-1) }).contains("-$0.01")

        till.sync.round()
        assertThat(server.journal).hasSize(before)
    }

    @Test
    fun `the drawer is counted against what should be in it, also after a restart`() = runBlocking<Unit> {
        till.moveCash(-50_00, "to the bank")
        restart()

        assertThat(till.shift?.cashCents).isEqualTo(50_00)
        assertThat(till.closeShift(49_00)).isEqualTo(-1_00)
        till.sync.round()
        assertThat(server.journal.last().content.read<ShiftClosedDto>().countedCents).isEqualTo(49_00)
    }

    @Test
    fun `a drawer gives only what is in it`() = runBlocking<Unit> {
        assertThat(refusal { till.moveCash(-100_01, "to the bank") }).contains("only $100.00")
        assertThat(till.shift?.cashCents).isEqualTo(100_00)
    }

    @Test
    fun `a till that was never enrolled says so`(@TempDir other: Path) = runBlocking<Unit> {
        assertThat(refusal { Till.open(other, server) }).contains("Enrol")
    }
}
