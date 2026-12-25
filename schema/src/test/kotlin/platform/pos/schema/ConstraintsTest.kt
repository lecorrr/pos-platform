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

/**
 * Each check, each exclusion and whatever may be there only once, broken once. The application gives nicer messages; the
 * database has the last word.
 */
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

    /** Whoever adds a rule adds its violation. Primary and foreign keys need none: they are the same for every table. */
    @Test
    fun `no rule is left out here`() {
        val rules = TestDatabase.app.connection.use {
            it.column(
                """
                SELECT conname FROM pg_constraint JOIN pg_class ON pg_class.oid = conrelid
                WHERE connamespace = 'public'::regnamespace AND contype IN ('c', 'u', 'x')
                  AND relname <> 'flyway_schema_history'
                UNION
                SELECT indexrelid::regclass::text FROM pg_index JOIN pg_class ON pg_class.oid = indrelid
                WHERE relnamespace = 'public'::regnamespace AND indisunique AND indpred IS NOT NULL
                """.trimIndent(),
            )
        }

        assertThat(violations().map { it.get().first() }).containsAll(rules)
    }

    private fun violations(): List<Arguments> = listOf(
        arguments("merchants_name_has_a_sane_length", "UPDATE merchants SET name = ''"),
        arguments("merchants_price_book_version_is_positive", "UPDATE merchants SET price_book_version = 0"),
        arguments("merchants_points_per_dollar_in_range", "UPDATE merchants SET points_per_dollar = 101"),
        arguments("merchants_drawer_tolerance_not_negative", "UPDATE merchants SET drawer_tolerance_cents = -1"),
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
        arguments(
            "invitations_one_per_user",
            """INSERT INTO invitations SELECT sha256(n::text::bytea), :merchant, :user, now()
                   FROM generate_series(1, 2) n""",
        ),
        arguments(
            "passwords_one_per_user",
            "INSERT INTO passwords SELECT gen_random_uuid(), :merchant, :user, 'x' FROM generate_series(1, 2)",
        ),
        arguments("registers_name_once_per_store", register("'Front'", "0")),
        arguments("registers_last_seq_not_negative", register("'Back'", "-1")),
        arguments(
            "register_tokens_token_is_hashed",
            "INSERT INTO register_tokens VALUES ('plain-text', :merchant, :register)",
        ),
        arguments(
            "register_tokens_one_per_register",
            """INSERT INTO register_tokens SELECT sha256(n::text::bytea), :merchant, :register
                   FROM generate_series(1, 2) n""",
        ),
        arguments(
            "enrolment_codes_code_is_hashed",
            "INSERT INTO enrolment_codes VALUES ('plain-text', :merchant, :register, now())",
        ),
        arguments(
            "enrolment_codes_one_per_register",
            """INSERT INTO enrolment_codes SELECT sha256(n::text::bytea), :merchant, :register, now()
                   FROM generate_series(1, 2) n""",
        ),
        arguments("stores_name_once_per_merchant", store("'Main'", "'NONE'")),
        arguments("stores_cash_rounding_is_known", store("'Second'", "'NEAREST_DIME'")),
        arguments("tax_categories_name_is_a_slug", "INSERT INTO tax_categories VALUES (:merchant, 'Wine & Beer')"),
        // Two prices for one product in the same version of the price book.
        arguments("products_pkey", product(":product", "'[5,9)'", "'MUG-2'", "100")),
        arguments("products_sku_names_one_product", product("gen_random_uuid()", "'[5,)'", "'MUG-1'", "100")),
        arguments("products_price_in_range", product("gen_random_uuid()", "'[5,)'", "'CAP-1'", "-1")),
        arguments("products_versions_not_empty", product("gen_random_uuid()", "'[5,5)'", "'CAP-1'", "100")),
        arguments(
            "products_barcode_names_one_product",
            """INSERT INTO products (merchant_id, product_id, versions, sku, barcode, name, tax_category, price_cents)
                   SELECT :merchant, gen_random_uuid(), '[5,)', 'CAP-' || n, '4006381333931', 'Cap', 'general', 100
                   FROM generate_series(1, 2) n""",
        ),
        arguments(
            "tax_rates_rate_in_range",
            "INSERT INTO tax_rates VALUES (:merchant, :store, 'general', 'NY', '[1,)', 300001)",
        ),
        arguments(
            "tax_rates_versions_not_empty",
            "INSERT INTO tax_rates VALUES (:merchant, :store, 'general', 'NY', '[1,1)', 88750)",
        ),
        arguments(
            "promotions_versions_not_empty",
            """INSERT INTO promotions (merchant_id, promotion_id, versions, product_id, name, kind, rate_millionths)
                   VALUES (:merchant, gen_random_uuid(), '[2,2)', :product, 'Deal', 'PERCENT_OFF', 100000)""",
        ),
        arguments("promotions_have_the_fields_of_their_kind", promotion("'PERCENT_OFF', NULL, 3, 500")),
        arguments("promotions_have_the_fields_of_their_kind", promotion("'MULTI_BUY', NULL, 1, 500")),
        arguments("promotions_have_the_fields_of_their_kind", promotion("'FREE', NULL, NULL, NULL")),
        arguments("journal_entries_pkey", entry("1", "sha256('y')")),
        arguments("journal_entries_seq_starts_at_one", entry("0", "sha256('y')")),
        arguments("journal_entries_content_is_hashed", entry("4", "'y'")),
        arguments("sales_pkey", sale(":sale", "2", "100", "0", "'token-2'")),
        arguments("sales_one_per_journal_entry", sale("gen_random_uuid()", "1", "100", "0", "'token-2'")),
        arguments("sales_receipt_token_once", sale("gen_random_uuid()", "2", "100", "0", "'token-1'")),
        arguments("sales_net_not_negative", sale("gen_random_uuid()", "2", "-1", "0", "'token-2'")),
        arguments("sales_cash_rounding_is_small", sale("gen_random_uuid()", "2", "100", "3", "'token-2'")),
        arguments(
            "sales_tax_not_negative",
            """INSERT INTO sales (merchant_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at,
                                  business_date, price_book_version, net_cents, tax_cents, cash_rounding_cents, receipt_token)
                   VALUES (:merchant, gen_random_uuid(), :register, 2, :store, :shift, 'Ann', now(), current_date, 1,
                           100, -1, 0, 'token-2')""",
        ),
        arguments("sale_lines_add_up", line("quantity", "1", "1199")),
        arguments("sale_lines_amounts_not_negative", line("quantity", "1", "1200", taxCents = "-1")),
        arguments("sale_lines_quantity_is_positive", line("quantity", "0", "0")),
        arguments("refunds_net_not_negative", refunds("1", amounts = "-1, 0, 0")),
        arguments("refunds_tax_not_negative", refunds("1", amounts = "100, -1, 0")),
        arguments("refunds_cash_rounding_is_small", refunds("1", amounts = "100, 0, 3")),
        arguments("refunds_one_per_journal_entry", refunds("1, 1", amounts = "100, 0, 0")),
        arguments("refunds_receipt_token_once", refunds("1, 2", amounts = "100, 0, 0", token = "'token-2'")),
        arguments("refund_lines_quantity_is_positive", refundLine("0, 100, 9")),
        arguments("refund_lines_amounts_not_negative", refundLine("1, -1, 9")),
        arguments("tenders_kind_is_known", tender(":sale, NULL", "'CHECK', 100, NULL, NULL, NULL")),
        arguments(
            "tenders_processor_ref_once",
            """INSERT INTO tenders (merchant_id, register_id, seq, tender_no, store_id, shift_id, occurred_at, business_date,
                                    sale_id, kind, amount_cents, processor_ref, card_brand, card_last4)
                   SELECT :merchant, :register, 1, n, :store, :shift, now(), current_date,
                          :sale, 'CARD', 100, 'ref-1234', 'visa', '4242' FROM generate_series(1, 2) n""",
        ),
        arguments("tenders_pay_for_a_sale_or_a_refund", tender("NULL, NULL", "'CASH', 100, NULL, NULL, NULL")),
        arguments(
            "tenders_pay_for_a_sale_or_a_refund",
            tender(":sale, gen_random_uuid()", "'CASH', 100, NULL, NULL, NULL"),
        ),
        arguments("tenders_card_details_belong_to_cards", tender(":sale, NULL", "'CARD', 100, NULL, NULL, NULL")),
        arguments(
            "tenders_card_details_belong_to_cards",
            tender(":sale, NULL", "'CASH', 100, 'ref-1234', 'visa', '4242'"),
        ),
        arguments("tenders_amount_is_not_zero", tender(":sale, NULL", "'CASH', 0, NULL, NULL, NULL")),
        arguments(
            "shifts_are_counted_when_closed",
            """INSERT INTO shifts (merchant_id, shift_id, register_id, store_id, opened_at, opened_by, float_cents, closed_at)
                   VALUES (:merchant, :shift, :register, :store, now(), 'Ann', 0, now())""",
        ),
        arguments(
            "shifts_float_not_negative",
            """INSERT INTO shifts (merchant_id, shift_id, register_id, store_id, opened_at, opened_by, float_cents)
                   VALUES (:merchant, :shift, :register, :store, now(), 'Ann', -1)""",
        ),
        arguments(
            "cash_movements_amount_is_not_zero",
            "INSERT INTO cash_movements VALUES (:merchant, :register, 1, :shift, 'Ann', 0, 'Change', now())",
        ),
        arguments(
            "members_phone_once_per_merchant",
            "INSERT INTO members (merchant_id, phone, name) VALUES (:merchant, '+12125550123', 'Twin')",
        ),
        arguments(
            "members_phone_is_a_us_number",
            "INSERT INTO members (merchant_id, phone, name) VALUES (:merchant, '555-0123', 'M')",
        ),
        arguments(
            "redemptions_points_are_positive",
            "INSERT INTO redemptions VALUES (:merchant, gen_random_uuid(), :member, :register, 0, 'HELD')",
        ),
        arguments(
            "redemptions_state_is_known",
            "INSERT INTO redemptions VALUES (:merchant, gen_random_uuid(), :member, :register, 5, 'LOST')",
        ),
        arguments(
            "point_movements_kind_is_known",
            "INSERT INTO point_movements VALUES (:merchant, :member, 'GIFT', gen_random_uuid(), -5, now())",
        ),
        arguments(
            "point_movements_have_the_sign_of_their_kind",
            "INSERT INTO point_movements VALUES (:merchant, :member, 'REDEEMED', gen_random_uuid(), 5, now())",
        ),
        arguments(
            "settlements_have_the_fields_of_their_state",
            """INSERT INTO settlements (merchant_id, file_name, uploaded_by, state)
                   VALUES (:merchant, 'a.csv', :user, 'IMPORTED')""",
        ),
        arguments(
            "settlements_state_is_known",
            """INSERT INTO settlements (merchant_id, file_name, uploaded_by, state)
                   VALUES (:merchant, 'a.csv', :user, 'LOST')""",
        ),
        arguments(
            "settlements_file_once",
            """INSERT INTO settlements (merchant_id, file_name, uploaded_by, state, content_hash, settled_on, payments,
                                        gross_cents, fee_cents)
                   SELECT :merchant, 'a.csv', :user, 'IMPORTED', sha256('x'), current_date, 0, 0, 0
                   FROM generate_series(1, 2)""",
        ),
        arguments(
            "discrepancies_kind_is_known",
            """INSERT INTO discrepancies (merchant_id, kind, subject, detail)
                   VALUES (:merchant, 'A_FEELING', 'x', 'x')""",
        ),
        arguments(
            "discrepancies_are_found_once",
            """INSERT INTO discrepancies (merchant_id, kind, subject, detail)
                   SELECT :merchant, 'NOT_SETTLED', 'x', 'x' FROM generate_series(1, 2)""",
        ),
        arguments(
            "discrepancies_open_ones_have_no_closer",
            """INSERT INTO discrepancies (merchant_id, kind, subject, detail, closed_by)
                   VALUES (:merchant, 'NOT_SETTLED', 'x', 'x', :user)""",
        ),
        arguments(
            "discrepancies_closing_has_a_note",
            """INSERT INTO discrepancies (merchant_id, kind, subject, detail, closed_at)
                   VALUES (:merchant, 'NOT_SETTLED', 'x', 'x', now())""",
        ),
        arguments("outbox_topic_is_known", "INSERT INTO outbox (topic, body) VALUES ('gossip', '{}')"),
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

    private fun register(name: String, lastSeq: String) =
        """INSERT INTO registers (merchant_id, store_id, name, last_seq) VALUES (:merchant, :store, $name, $lastSeq)"""

    private fun entry(seq: String, hash: String) =
        """INSERT INTO journal_entries (merchant_id, register_id, seq, kind, occurred_at, content, content_hash)
           VALUES (:merchant, :register, $seq, 'SALE', now(), '{}', $hash)"""

    private fun product(id: String, versions: String, sku: String, priceCents: String) =
        """INSERT INTO products (merchant_id, product_id, versions, sku, name, tax_category, price_cents)
           VALUES (:merchant, $id, $versions, $sku, 'Thing', 'general', $priceCents)"""

    private fun promotion(rule: String) = """INSERT INTO promotions
               (merchant_id, promotion_id, versions, product_id, name, kind, rate_millionths, group_size, group_price_cents)
           VALUES (:merchant, gen_random_uuid(), '[2,)', :product, 'Deal', $rule)"""

    private fun sale(id: String, seq: String, netCents: String, rounding: String, token: String) =
        """INSERT INTO sales (merchant_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at, business_date,
                              price_book_version, net_cents, tax_cents, cash_rounding_cents, receipt_token)
           VALUES (:merchant, $id, :register, $seq, :store, :shift, 'Ann', now(), current_date, 1, $netCents, 0, $rounding, $token)"""

    /** One refund for each of the entries [seqs]. */
    private fun refunds(seqs: String, amounts: String, token: String = "gen_random_uuid()") =
        """INSERT INTO refunds (merchant_id, refund_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at,
                                business_date, net_cents, tax_cents, cash_rounding_cents, receipt_token)
           SELECT :merchant, gen_random_uuid(), :sale, :register, seq, :store, :shift, 'Ann', now(),
                  current_date, $amounts, $token FROM unnest(ARRAY[$seqs]) seq"""

    private fun refundLine(quantityAndAmounts: String) =
        "INSERT INTO refund_lines VALUES (:merchant, gen_random_uuid(), 1, $quantityAndAmounts)"

    private fun line(field: String, quantity: String, netCents: String, taxCents: String = "0") =
        """INSERT INTO sale_lines (merchant_id, sale_id, line_no, product_id, product_name, tax_category, $field,
                                   unit_price_cents, promotion_cents, reward_cents, net_cents, tax_cents)
           VALUES (:merchant, :sale, 1, :product, 'Mug', 'general', $quantity, 1200, 0, 0, $netCents, $taxCents)"""

    private fun tender(paysFor: String, details: String) =
        """INSERT INTO tenders (merchant_id, register_id, seq, tender_no, store_id, shift_id, occurred_at, business_date,
                                sale_id, refund_id, kind, amount_cents, processor_ref, card_brand, card_last4)
           VALUES (:merchant, :register, 1, 1, :store, :shift, now(), current_date, $paysFor, $details)"""
}
