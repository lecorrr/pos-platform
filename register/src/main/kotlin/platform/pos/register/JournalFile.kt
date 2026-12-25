package platform.pos.register

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import platform.pos.register.contract.JournalEntryDto
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.zip.CRC32
import kotlin.io.path.deleteExisting
import kotlin.io.path.name

/** The journal cannot be used. A person has to look at it, because guessing here means losing sales. */
class JournalDamaged(message: String) : IOException(message)

/**
 * Everything the till did, in order. An entry is on the disk before the customer gets a receipt, and only then does it
 * count. The server gets it whenever there is a network.
 *
 * Each line is a checksum and an entry as JSON. The numbers go up by one. A new file starts every [entriesPerFile]
 * entries, so that old ones can be deleted.
 *
 * @param seen is called for each entry that is there already, in order
 */
class JournalFile(
    private val directory: Path,
    private val clock: Clock,
    private val entriesPerFile: Int = 5_000,
    seen: (JournalEntryDto) -> Unit = {},
) : AutoCloseable {
    private class Part(val file: Path, val firstSeq: Long)

    /** Where an entry is. */
    private class Position(val part: Part, val offset: Long, val length: Int)

    private val lock: FileLock = lockDirectory()
    private val parts = ArrayDeque<Part>()
    private val positions = ArrayDeque<Position>()

    /** The last part, and where its last entry ends. */
    private var channel: FileChannel? = null
    private var end = 0L

    /** The oldest entry that is still here. */
    @get:Synchronized
    var firstSeq = 1L
        private set

    @get:Synchronized
    val lastSeq: Long get() = firstSeq + positions.size - 1

    init {
        try {
            val files = Files.list(directory).use { all -> all.filter { it.name.endsWith(SUFFIX) }.sorted().toList() }
            if (files.isEmpty()) throw JournalDamaged("There is no journal in $directory")
            files.forEachIndexed { index, file ->
                read(Part(file, file.name.removeSuffix(SUFFIX).toLong()), isLast = index == files.lastIndex, seen)
            }
        } catch (failure: Exception) {
            lock.channel().close()
            throw failure
        }
    }

    /** Returns when the entry is safely on the disk. If it throws, there is no such entry. */
    @Synchronized
    fun append(kind: String, content: JsonObject): JournalEntryDto {
        val entry = JournalEntryDto(lastSeq + 1, kind, clock.instant().toString(), content)
        val line = encode(entry)
        if (entry.seq >= parts.last().firstSeq + entriesPerFile) {
            channel?.close()
            channel = null
            parts += Part(createPart(directory, entry.seq), entry.seq)
            end = 0
        }
        val channel = channel ?: FileChannel.open(parts.last().file, WRITE).also { channel = it }
        try {
            // The disk was full at the last attempt, and not even this worked then.
            channel.truncate(end)
            channel.position(end)
            channel.writeToDisk(line)
        } catch (failure: IOException) {
            channel.truncate(end)
            throw failure
        }
        positions += Position(parts.last(), end, line.size)
        end += line.size
        return entry
    }

    /** Entries from number [seq] on: at most [limit], and only the first if that alone is larger than [maxBytes]. */
    @Synchronized
    fun from(seq: Long, limit: Int, maxBytes: Int = Int.MAX_VALUE): List<JournalEntryDto> {
        require(seq >= firstSeq) { "Entry $seq was deleted here long ago, the journal starts at $firstSeq" }
        val wanted = mutableListOf<Position>()
        var bytes = 0L
        for (index in (seq - firstSeq).toInt() until positions.size) {
            bytes += positions[index].length
            if (wanted.size == limit || (wanted.isNotEmpty() && bytes > maxBytes)) break
            wanted += positions[index]
        }
        return wanted.groupBy { it.part.file }.flatMap { (file, inFile) ->
            FileChannel.open(file, READ).use { channel -> inFile.map { decode(channel.read(it), file) } }
        }
    }

    /**
     * Deletes files whose entries are all older than [age], and that the server has. They have to outlive the backups
     * of the server, because after a restore the tills hand over again what it lost.
     */
    @Synchronized
    fun forget(age: Duration, serverHas: Long) {
        val before = clock.instant().minus(age)
        while (parts.size > 1) {
            val last = parts[1].firstSeq - 1
            if (last > serverHas || Instant.parse(from(last, 1).single().occurredAt) >= before) return
            parts.removeFirst().file.deleteExisting()
            repeat((last - firstSeq + 1).toInt()) { positions.removeFirst() }
            firstSeq = last + 1
        }
    }

    @Synchronized
    override fun close() {
        channel?.close()
        lock.channel().close()
    }

    /** Two programs that write to one journal would use each number twice. */
    private fun lockDirectory(): FileLock {
        val channel = FileChannel.open(directory.resolve("lock"), CREATE, WRITE)
        val lock = try {
            channel.tryLock()
        } catch (_: OverlappingFileLockException) {
            null
        }
        if (lock == null) {
            channel.close()
            throw IOException("Another program is using the journal in $directory")
        }
        return lock
    }

    /**
     * Reads a file and checks it. Only the very last line can be half written: the power failed before [append]
     * returned, so nobody got a receipt for it. It is cut off. Anything else means that the disk lost data.
     */
    private fun read(part: Part, isLast: Boolean, seen: (JournalEntryDto) -> Unit) {
        if (parts.isEmpty()) firstSeq = part.firstSeq
        if (part.firstSeq != lastSeq + 1) throw JournalDamaged("An entry is missing before ${part.file}")
        parts += part
        end = 0

        val bytes = Files.readAllBytes(part.file)
        while (end < bytes.size) {
            val start = end.toInt()
            val next = bytes.endOfLine(start)
            val entry = next?.let { decodeOrNull(bytes.copyOfRange(start, it)) }
            if (entry == null || entry.seq != lastSeq + 1) {
                val isTheEnd = isLast && (next == null || next == bytes.size)
                if (!isTheEnd) throw JournalDamaged("${part.file} is damaged at byte $end, after entry $lastSeq")
                FileChannel.open(part.file, WRITE).use {
                    it.truncate(end)
                    it.force(true)
                }
                return
            }
            positions += Position(part, end, next - start)
            end = next.toLong()
            seen(entry)
        }
    }

    private fun ByteArray.endOfLine(start: Int): Int? {
        var index = start
        while (index < size) if (this[index++] == NEW_LINE) return index
        return null
    }

    private fun FileChannel.read(position: Position): ByteArray {
        val buffer = ByteBuffer.allocate(position.length)
        while (buffer.hasRemaining()) {
            if (read(buffer, position.offset + buffer.position()) < 0) break
        }
        return buffer.array()
    }

    private fun encode(entry: JournalEntryDto): ByteArray {
        val json = Json.encodeToString(entry).encodeToByteArray()
        return checksum(json) + SPACE + json + NEW_LINE
    }

    private fun decode(line: ByteArray, file: Path): JournalEntryDto =
        decodeOrNull(line) ?: throw JournalDamaged("A line in $file changed since it was written")

    private fun decodeOrNull(line: ByteArray): JournalEntryDto? {
        if (line.size < CHECKSUM_LENGTH + 2) return null
        val content = line.copyOfRange(CHECKSUM_LENGTH + 1, line.size - 1)
        if (!checksum(content).contentEquals(line.copyOf(CHECKSUM_LENGTH))) return null
        return Json.decodeFromString(content.decodeToString())
    }

    private fun checksum(content: ByteArray): ByteArray =
        "%08x".format(CRC32().apply { update(content) }.value).encodeToByteArray()

    companion object {
        private const val SUFFIX = ".journal"
        private const val CHECKSUM_LENGTH = 8
        private const val NEW_LINE = '\n'.code.toByte()
        private const val SPACE = ' '.code.toByte()

        /** @param lastSeq the last number that was used: 0, or more for a till that replaces a broken one */
        fun create(directory: Path, lastSeq: Long) {
            Files.createDirectories(directory)
            createPart(directory, lastSeq + 1)
        }

        private fun createPart(directory: Path, firstSeq: Long): Path {
            val file = directory.resolve("%012d$SUFFIX".format(firstSeq))
            FileChannel.open(file, CREATE_NEW, WRITE).close()
            directory.syncDirectory()
            return file
        }
    }
}
