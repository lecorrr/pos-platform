package platform.pos.register

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import platform.pos.register.contract.RegisterStateDto
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.exists
import kotlin.io.path.readText

/** How a till reaches the server. The token is as good as a key to the drawer. */
@Serializable
class Access(val address: String, val token: String)

/** Where a till keeps its things. */
internal class TillDirectory(path: Path) {
    val access: Path = path.resolve("access.json")
    val shop: Path = path.resolve("shop.json")
    val prices: Path = path.resolve("prices.json")
    val unfinished: Path = path.resolve("unfinished.json")
    val journal: Path = path.resolve("journal")
}

/** Null when this directory is no till. */
fun accessOf(directory: Path): Access? =
    TillDirectory(directory).access.takeIf { it.exists() }?.let { Json.decodeFromString(it.readText()) }

/**
 * Makes a till of this directory. Also for a till that was locked out: it gets a new token and keeps its journal.
 *
 * @param code the one-time code from the office
 */
suspend fun enrol(directory: Path, address: String, code: String, server: PosServer): RegisterStateDto {
    val files = TillDirectory(directory)
    val before = if (files.shop.exists()) Json.decodeFromString<RegisterStateDto>(files.shop.readText()) else null
    val enrolment = server.enrol(code)
    val state = enrolment.state
    if (before != null && before.registerId != state.registerId) {
        throw NotPossible("This is ${before.registerName} already. ${state.registerName} needs a directory of its own")
    }
    Files.createDirectories(directory)
    if ("posix" in FileSystems.getDefault().supportedFileAttributeViews()) {
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"))
    }
    if (!files.journal.exists()) JournalFile.create(files.journal, state.lastSeq)
    files.shop.replaceContent(Json.encodeToString(state))
    files.access.replaceContent(Json.encodeToString(Access(address, enrolment.token)))
    return state
}
