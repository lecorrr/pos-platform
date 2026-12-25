package platform.pos.api.journal

import jakarta.validation.Validator
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.json.JsonMapper

/** Turns the content of an entry into the type of its kind, and checks it against the limits in the contract. */
@Component
class EntryReader(private val json: JsonMapper, private val validator: Validator) {
    final inline fun <reified T : Any> read(entry: JournalEntry): T = read(entry, T::class.java)

    fun <T : Any> read(entry: JournalEntry, type: Class<T>): T {
        val content =
            try {
                json.treeToValue(entry.content, type)
            } catch (failure: JacksonException) {
                throw UnusableEntry("The content does not fit ${entry.kind}: ${failure.originalMessage}")
            }
        val violations = validator.validate(content)
        if (violations.isNotEmpty()) {
            throw UnusableEntry(violations.map { "${it.propertyPath}: ${it.message}" }.sorted().joinToString("; "))
        }
        return content
    }
}
