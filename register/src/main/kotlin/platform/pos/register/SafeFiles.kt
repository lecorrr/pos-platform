package platform.pos.register

import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import kotlin.io.path.exists
import kotlin.io.path.readText

/*
 * Somebody will pull the plug of a till in the middle of a write. What a function here has written is on the disk when
 * it returns, and a file is either the old one or the new one.
 */

/** One value in a file of its own. */
class Stored<T>(private val file: Path, private val serializer: KSerializer<T>, initial: () -> T) {
    @Volatile
    var value: T = if (file.exists()) json.decodeFromString(serializer, file.readText()) else initial()
        private set

    fun replace(next: T) {
        if (next == value) return
        file.replaceContent(json.encodeToString(serializer, next))
        value = next
    }

    private companion object {
        /** A till that went back to an older version finds things it does not know. */
        val json = Json { ignoreUnknownKeys = true }
    }
}

internal fun Path.replaceContent(text: String) {
    val next = resolveSibling("$fileName.next")
    FileChannel.open(next, CREATE, TRUNCATE_EXISTING, WRITE).use { it.writeToDisk(text.encodeToByteArray()) }
    Files.move(next, this, ATOMIC_MOVE, REPLACE_EXISTING)
    parent.syncDirectory()
}

internal fun FileChannel.writeToDisk(bytes: ByteArray) {
    val buffer = ByteBuffer.wrap(bytes)
    while (buffer.hasRemaining()) write(buffer)
    force(true)
}

/** Without this a new or renamed file can be missing after a power cut, although its content was written. */
internal fun Path.syncDirectory() {
    // Windows cannot open a directory. NTFS keeps a journal of its own for renames.
    if (System.getProperty("os.name").startsWith("Windows")) return
    FileChannel.open(this, READ).use { it.force(true) }
}
