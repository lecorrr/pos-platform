package platform.pos.schema

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RowLevelSecurityTest {
    private val merchant = Fixture.new()
    private val stranger = Fixture.new()

    @Test
    fun `covers every table of a merchant except those that say who is calling`() {
        val open =
            TestDatabase.app.connection.use {
                it.column(
                    """
                    SELECT c.relname FROM pg_class c JOIN pg_attribute a ON a.attrelid = c.oid
                    WHERE a.attname = 'merchant_id' AND c.relkind = 'r' AND NOT (c.relrowsecurity AND c.relforcerowsecurity)
                    ORDER BY c.relname
                    """.trimIndent(),
                )
            }

        assertThat(open).containsExactly("enrolment_codes", "invitations", "passwords", "register_tokens")
    }

    private fun tenantTables(): List<String> = TestDatabase.app.connection.use {
        it.column("SELECT relname FROM pg_class WHERE relrowsecurity AND relkind = 'r' ORDER BY relname")
    }

    @ParameterizedTest
    @MethodSource("tenantTables")
    fun `shows only the rows of the merchant in the transaction`(table: String) {
        val merchants =
            TestDatabase.asMerchant(
                merchant.merchantId,
            ) { it.column("SELECT DISTINCT merchant_id FROM $table") }

        assertThat(merchants).isSubsetOf(merchant.merchantId.toString())
    }

    @ParameterizedTest
    @MethodSource("tenantTables")
    fun `shows nothing at all without a merchant`(table: String) {
        assertThatThrownBy { TestDatabase.app.connection.use { it.column("SELECT 1 FROM $table") } }
            .hasMessageContaining("app.merchant_id")
    }

    @Test
    fun `refuses rows for another merchant`() {
        assertThatThrownBy {
            TestDatabase.asMerchant(merchant.merchantId) {
                it.update(stranger.fill("INSERT INTO tax_categories (merchant_id, name) VALUES (:merchant, 'planted')"))
            }
        }.hasMessageContaining("row-level security")
    }

    @Test
    fun `does not find the rows of another merchant to change them`() {
        val changed =
            TestDatabase.asMerchant(merchant.merchantId) {
                it.update(stranger.fill("UPDATE products SET price_cents = 1 WHERE product_id = :product"))
            }

        assertThat(changed).isZero()
    }

    @Test
    fun `forgets the merchant at the end of the transaction, so a pooled connection carries none over`() {
        TestDatabase.app.connection.use { connection ->
            connection.autoCommit = false
            connection.update("SELECT set_config('app.merchant_id', ?, true)", merchant.merchantId.toString())
            assertThat(connection.column("SELECT name FROM stores")).containsExactly("Main")
            connection.commit()

            assertThatThrownBy { connection.column("SELECT name FROM stores") }.hasMessageContaining("uuid")
        }
    }
}
