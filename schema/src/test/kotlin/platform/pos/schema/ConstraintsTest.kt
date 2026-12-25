package platform.pos.schema

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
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
        // Two prices for one product in the same version of the price book.
        arguments("products_pkey", product(":product", "'[5,9)'", "'MUG-2'", "100")),
        arguments("products_sku_names_one_product", product("gen_random_uuid()", "'[5,)'", "'MUG-1'", "100")),
        arguments("products_price_in_range", product("gen_random_uuid()", "'[5,)'", "'CAP-1'", "-1")),
        arguments("products_versions_not_empty", product("gen_random_uuid()", "'[5,5)'", "'CAP-1'", "100")),
        arguments(
            "tax_rates_rate_in_range",
            "INSERT INTO tax_rates VALUES (:merchant, :store, 'general', 'NY', '[1,)', 300001)",
        ),
        arguments("promotions_have_the_fields_of_their_kind", promotion("'PERCENT_OFF', NULL, 3, 500")),
        arguments("promotions_have_the_fields_of_their_kind", promotion("'MULTI_BUY', NULL, 1, 500")),
        arguments("promotions_have_the_fields_of_their_kind", promotion("'FREE', NULL, NULL, NULL")),
    )

    @Test
    fun `a promotion ends with its product at the latest`() {
        assertThatThrownBy {
            TestDatabase.asMerchant(fixture.merchantId) {
                it.update(fixture.fill(promotion("'PERCENT_OFF', 100000, NULL, NULL")))
                it.update(fixture.fill("UPDATE products SET versions = '[1,7)' WHERE product_id = :product"))
            }
        }.hasMessageContaining("promotions_product_is_sold_all_the_time")
    }

    @Test
    fun `a new price keeps the promotion, because the versions leave no gap`() {
        val shop = Fixture.new()

        TestDatabase.asMerchant(shop.merchantId) {
            it.update(shop.fill(promotion("'PERCENT_OFF', 100000, NULL, NULL")))
            it.update(shop.fill("UPDATE products SET versions = '[1,7)' WHERE product_id = :product"))
            it.update(shop.fill(product(":product", "'[7,)'", "'MUG-1'", "1300")))
        }

        val prices =
            TestDatabase.asMerchant(shop.merchantId) {
                it.column(
                    "SELECT price_cents FROM products WHERE versions @> 6::bigint OR versions @> 7::bigint ORDER BY versions",
                )
            }
        assertThat(prices).containsExactly("1200", "1300")
    }

    private fun store(name: String, cashRounding: String) =
        """INSERT INTO stores (merchant_id, name, address, time_zone, cash_rounding)
           VALUES (:merchant, $name, '2 Main St', 'America/New_York', $cashRounding)"""

    private fun product(id: String, versions: String, sku: String, priceCents: String) =
        """INSERT INTO products (merchant_id, product_id, versions, sku, name, tax_category, price_cents)
           VALUES (:merchant, $id, $versions, $sku, 'Thing', 'general', $priceCents)"""

    private fun promotion(rule: String) = """INSERT INTO promotions
               (merchant_id, promotion_id, versions, product_id, name, kind, rate_millionths, group_size, group_price_cents)
           VALUES (:merchant, gen_random_uuid(), '[2,)', :product, 'Deal', $rule)"""
}
