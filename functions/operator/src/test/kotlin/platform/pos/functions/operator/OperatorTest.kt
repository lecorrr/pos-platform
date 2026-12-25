package platform.pos.functions.operator

import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import platform.pos.schema.TestDatabase
import java.util.UUID

class OperatorTest {
    private val database = TestDatabase.createEmptyDatabase("operator_${UUID.randomUUID().toString().take(8)}")
    private val operator = Operator(database) { TestDatabase.APP_PASSWORD }

    private fun run(command: String) = operator.run(Operator.parse(command))

    private fun createMerchant(email: String) = run(
        """{"action":"create-merchant","name":"Hudson","ownerName":"Olga","ownerEmail":"$email"}""",
    ) as Answer.MerchantCreated

    @Test
    fun `migrating says which version the schema has, every time`() {
        val first = run("""{"action":"migrate"}""")

        assertThat(run("""{"action":"migrate"}""")).isEqualTo(first)
        assertThat(Operator.write(first)).matches("""\{"action":"migrated","schemaVersion":"\d+"}""")
    }

    @Test
    fun `an e-mail address that signs in already gets no second merchant, and is not in the message`() {
        run("""{"action":"migrate"}""")
        createMerchant("olga@example.com")

        assertThatThrownBy { createMerchant("Olga@example.com") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Somebody signs in with this e-mail address already")
            .hasNoCause()
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{}",
            """{"action":"drop-everything"}""",
            """{"action":"create-merchant","name":"Hudson"}""",
            """{"action":"migrate","force":true}""",
        ],
    )
    fun `a command that is not understood does nothing`(command: String) {
        assertThatThrownBy { Operator.parse(command) }.isInstanceOf(SerializationException::class.java)
    }
}
