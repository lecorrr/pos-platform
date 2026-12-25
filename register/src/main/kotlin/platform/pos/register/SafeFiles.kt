package platform.pos.register

import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/*
 * Somebody will pull the plug of a till in the middle of a write. What a function here has written is on the disk when
 * it returns, and a file is either the old one or the new one.
 */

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
