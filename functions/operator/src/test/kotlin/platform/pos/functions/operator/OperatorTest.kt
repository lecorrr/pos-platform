package platform.pos.functions.operator

import kotlinx.serialization.SerializationException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import platform.pos.schema.TestDatabase
import platform.pos.schema.column
import platform.pos.schema.update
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
    fun `after a restore tills load the whole price book and everybody signs in again`() {
        run("""{"action":"migrate"}""")
        val merchants = listOf("a@example.com", "b@example.com").map { createMerchant(it).merchantId }
        database.connection.use {
            it.update(
                """
                INSERT INTO spring_session (primary_id, session_id, creation_time, last_access_time,
                                            max_inactive_interval, expiry_time)
                VALUES ('1', '1', 0, 0, 1800, 0)
                """,
            )
        }

        val answer = run("""{"action":"after-restore"}""")

        assertThat(answer).isEqualTo(Answer.Restored(merchants = 2, sessionsEnded = 1))
        database.connection.use { connection ->
            for (merchant in merchants) {
                connection.autoCommit = false
                connection.update("SELECT set_config('app.merchant_id', ?, true)", merchant)
                val versions = connection.column(
                    "SELECT price_book_version || ' ' || price_book_complete_before FROM merchants",
                )
                assertThat(versions).describedAs("each sees only itself again").containsExactly("1001 1001")
            }
        }
    }

    @Test
    fun `an e-mail address that signs in already gets no second merchant, and is not in the message`() {
        run("""{"action":"migrate"}""")
        createMerchant("olga@example.com")

        assertThatThrownBy { createMerchant("Olga@example.com") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("Somebody signs in with this e-mail address already")
            .hasNoCause()

        val merchants = (run("""{"action":"after-restore"}""") as Answer.Restored).merchants
        assertThat(merchants).describedAs("nothing is left behind").isEqualTo(1)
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
