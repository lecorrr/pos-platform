package platform.pos.register

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.deleteExisting
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

class JournalFileTest {
    @TempDir
    private lateinit var directory: Path
    private val clock = MovableClock()

    @BeforeEach
    fun create() = JournalFile.create(directory, lastSeq = 0)

    private fun open(entriesPerFile: Int = 5_000) = JournalFile(directory, clock, entriesPerFile)

    private fun content(text: String) = JsonObject(mapOf("text" to JsonPrimitive(text)))

    private fun JournalFile.fill(vararg texts: String) = texts.forEach { append("NOTE", content(it)) }

    private fun JournalFile.texts() =
        from(firstSeq, Int.MAX_VALUE).map { (it.content.getValue("text") as JsonPrimitive).content }

    private fun files() = directory.listDirectoryEntries("*.journal").sorted()

    @Test
    fun `entries are numbered from 1 and are still there after a restart`() {
        open().use { it.fill("a", "b\nwith a line break", "ü€😀") }

        val seen = mutableListOf<Long>()
        JournalFile(directory, clock) { seen += it.seq }.use { journal ->
            journal.fill("d")
            assertThat(journal.texts()).containsExactly("a", "b\nwith a line break", "ü€😀", "d")
            assertThat(journal.from(2, 2).map { it.seq }).containsExactly(2L, 3L)
            assertThat(journal.lastSeq).isEqualTo(4)
        }
        assertThat(seen).containsExactly(1L, 2L, 3L)
    }

    @Test
    fun `wherever a power cut stops the last write, the entries before it stay and the next one fits`() {
        open().use { it.fill("a", "b") }
        val file = files().single()
        val before = file.readBytes()
        open().use { it.fill("c") }
        val after = file.readBytes()

        for (size in before.size until after.size) {
            file.writeBytes(after.copyOf(size))
            open().use { journal ->
                assertThat(journal.lastSeq).describedAs("cut at $size").isEqualTo(2)
                journal.fill("again")
                assertThat(journal.texts()).containsExactly("a", "b", "again")
            }
            open().use { assertThat(it.lastSeq).isEqualTo(3) }
        }
    }

    @Test
    fun `a last line of zeros is a write that never happened`() {
        open().use { it.fill("a") }
        val file = files().single()
        file.writeBytes(file.readBytes() + ByteArray(100))

        open().use { assertThat(it.texts()).containsExactly("a") }
        assertThat(file.readBytes()).doesNotContain(0)
    }

    @Test
    fun `a byte that changed in the middle is noticed and nothing is thrown away`() {
        open().use { it.fill("a", "b", "c") }
        val file = files().single()
        val good = file.readBytes()

        for (index in 0 until good.size - 120 step 7) {
            val bad = good.copyOf().also { it[index] = (it[index] + 1).toByte() }
            file.writeBytes(bad)
            assertThatThrownBy { open() }.describedAs("byte $index").isInstanceOf(JournalDamaged::class.java)
            assertThat(file.readBytes()).isEqualTo(bad)
        }
        file.writeBytes(good)
        open().use { assertThat(it.lastSeq).isEqualTo(3) }
    }

    @Test
    fun `a missing file is noticed`() {
        open(entriesPerFile = 2).use { it.fill("a", "b", "c", "d", "e") }
        files()[1].deleteExisting()

        assertThatThrownBy { open(entriesPerFile = 2) }.isInstanceOf(JournalDamaged::class.java)
    }

    @Test
    fun `a batch goes over the ends of files and respects its limits`() {
        open(entriesPerFile = 2).use { journal ->
            journal.fill("a", "b", "c", "d", "e")

            assertThat(files().map { it.name })
                .containsExactly("000000000001.journal", "000000000003.journal", "000000000005.journal")
            assertThat(journal.from(2, 3).map { it.seq }).containsExactly(2L, 3L, 4L)
            val one = files().first().fileSize().toInt() / 2
            assertThat(journal.from(1, 10, maxBytes = 3 * one).map { it.seq }).containsExactly(1L, 2L, 3L)
            assertThat(journal.from(1, 10, maxBytes = 1).map { it.seq }).describedAs("never none").containsExactly(1L)
        }
    }

    @Test
    fun `only old entries that the server has are deleted`() {
        open(entriesPerFile = 2).use { journal ->
            journal.fill("a", "b")
            clock.now += Duration.ofDays(60)
            journal.fill("c", "d")
            clock.now += Duration.ofDays(31)
            journal.fill("e")

            journal.forget(Duration.ofDays(90), serverHas = 1)
            assertThat(journal.firstSeq).describedAs("the server lacks one").isEqualTo(1)
            journal.forget(Duration.ofDays(90), serverHas = 5)
            assertThat(journal.texts()).containsExactly("c", "d", "e")
            clock.now += Duration.ofDays(365)
            journal.forget(Duration.ofDays(90), serverHas = 5)
            assertThat(journal.texts()).describedAs("the last file stays").containsExactly("e")
            assertThatThrownBy { journal.from(3, 1) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        open(entriesPerFile = 2).use { journal ->
            journal.fill("f")
            assertThat(journal.from(5, 9).map { it.seq }).containsExactly(5L, 6L)
        }
    }

    @Test
    fun `a till that replaces a broken one goes on with its numbers`(@TempDir other: Path) {
        JournalFile.create(other, lastSeq = 57)

        JournalFile(other, clock).use { journal ->
            assertThat(journal.lastSeq).isEqualTo(57)
            assertThat(journal.append("NOTE", content("a")).seq).isEqualTo(58)
        }
        JournalFile(other, clock).use { assertThat(it.firstSeq to it.lastSeq).isEqualTo(58L to 58L) }
    }

    @Test
    fun `two programs cannot write to one journal`() {
        open().use {
            assertThatThrownBy { open() }.isInstanceOf(IOException::class.java).hasMessageContaining("Another program")
            it.fill("still works")
        }
        open().close()
    }
}
