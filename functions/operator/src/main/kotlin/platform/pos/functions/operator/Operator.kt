package platform.pos.functions.operator

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import platform.pos.schema.AfterRestore
import platform.pos.schema.Migrator
import platform.pos.schema.NewMerchant
import javax.sql.DataSource

/** What an operator can ask for, as JSON with the name in `action`. */
@Serializable
sealed interface Command {
    /** Brings the schema up to date and sets the password of the application. Part of every deployment. */
    @Serializable
    @SerialName("migrate")
    data object Migrate : Command

    /** Signs up a merchant. */
    @Serializable
    @SerialName("create-merchant")
    data class CreateMerchant(val name: String, val ownerName: String, val ownerEmail: String) : Command

    /** After a restore from a backup, before the tills come back. */
    @Serializable
    @SerialName("after-restore")
    data object AfterRestore : Command
}

@Serializable
sealed interface Answer {
    @Serializable
    @SerialName("migrated")
    data class Migrated(val schemaVersion: String) : Answer

    /** @property invitationToken for the first owner, to choose a password. It cannot be shown again. */
    @Serializable
    @SerialName("merchant-created")
    data class MerchantCreated(val merchantId: String, val invitationToken: String, val expiresAt: String) : Answer

    @Serializable
    @SerialName("restored")
    data class Restored(val merchants: Int, val sessionsEnded: Int) : Answer
}

/** Does what only the owner of the database can do. */
class Operator(private val owner: DataSource, private val appPassword: () -> String) {
    fun run(command: Command): Answer = when (command) {
        Command.Migrate -> Answer.Migrated(Migrator(owner).migrate(appPassword()))

        is Command.CreateMerchant ->
            NewMerchant(owner).create(command.name, command.ownerName, command.ownerEmail).let {
                Answer.MerchantCreated("${it.merchantId}", it.invitationToken, "${it.expiresAt}")
            }

        Command.AfterRestore -> AfterRestore(owner).run().let { Answer.Restored(it.merchants, it.sessionsEnded) }
    }

    companion object {
        private val json = Json { classDiscriminator = "action" }

        fun parse(text: String): Command = json.decodeFromString(text)

        fun write(answer: Answer): String = json.encodeToString(answer)
    }
}
