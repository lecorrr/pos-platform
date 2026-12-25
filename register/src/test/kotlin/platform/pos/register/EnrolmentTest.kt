package platform.pos.register

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID

class EnrolmentTest {
    @TempDir
    private lateinit var parent: Path
    private val directory by lazy { parent.resolve("till") }
    private val server = FakeServer()

    private suspend fun enrol() = enrol(directory, "https://pos.example.com", "K7QF-42MD-XW3A", server)

    @Test
    fun `only the user of the till can read its token`() = runBlocking<Unit> {
        enrol()

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(directory))).isEqualTo("rwx------")
        assertThat(accessOf(directory)?.token).isEqualTo("secret")
        assertThat(accessOf(parent)).isNull()
    }

    @Test
    fun `a till that was locked out keeps its journal and goes on`() = runBlocking<Unit> {
        enrol()
        Till.open(directory, server, FakeTerminal()).use { till ->
            server.isDown = true
            till.openShift("Mia", 0)
        }
        server.isDown = false
        enrol()

        Till.open(directory, server, FakeTerminal(), disk = Dispatchers.Unconfined).use { till ->
            assertThat(till.shift?.cashier).isEqualTo("Mia")
            assertThat(till.sync.round().waiting).isZero()
        }
        assertThat(server.kinds()).containsExactly(Kinds.SHIFT_OPENED)
    }

    @Test
    fun `one directory is one till`() = runBlocking<Unit> {
        enrol()
        server.state = server.state.copy(registerId = UUID.randomUUID().toString(), registerName = "Till 2")

        val refusal = assertThrows<NotPossible> { runBlocking { enrol() } }

        assertThat(refusal.message).contains("This is Till 1 already", "Till 2 needs a directory of its own")
    }
}
