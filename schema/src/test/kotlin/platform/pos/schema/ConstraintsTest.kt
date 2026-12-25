package platform.pos.schema

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import org.postgresql.util.PSQLException

/** Each rule the database guards, broken once. The application gives nicer messages; the database has the last word. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConstraintsTest {
    private val fixture = Fixture.new()

    @ParameterizedTest(name = "{0}")
    @MethodSource("violations")
    fun `the database refuses to break`(constraint: String, statement: String) {
        assertThatThrownBy { TestDatabase.asMerchant(fixture.merchantId) { it.update(fixture.fill(statement)) } }
            .isInstanceOfSatisfying(PSQLException::class.java) {
                assertThat(it.serverErrorMessage?.constraint).isEqualTo(constraint)
            }
    }

    private fun violations(): List<Arguments> = listOf(
        arguments(
            "users_role_is_known",
            "INSERT INTO users (merchant_id, email, name, role) VALUES (:merchant, 'a@example.com', 'A', 'ADMIN')",
        ),
        arguments(
            "users_email_is_lower_case",
            "INSERT INTO users (merchant_id, email, name, role) VALUES (:merchant, 'A@example.com', 'A', 'OWNER')",
        ),
        arguments(
            "users_email_once",
            """INSERT INTO users (merchant_id, email, name, role)
                   SELECT merchant_id, email, 'Twin', 'MANAGER' FROM users WHERE user_id = :user""",
        ),
        arguments(
            "invitations_token_is_hashed",
            "INSERT INTO invitations VALUES ('plain-text', :merchant, :user, now())",
        ),
        arguments("stores_name_once_per_merchant", store("'Main'", "'NONE'")),
        arguments("stores_cash_rounding_is_known", store("'Second'", "'NEAREST_DIME'")),
    )

    private fun store(name: String, cashRounding: String) =
        """INSERT INTO stores (merchant_id, name, address, time_zone, cash_rounding)
           VALUES (:merchant, $name, '2 Main St', 'America/New_York', $cashRounding)"""
}
