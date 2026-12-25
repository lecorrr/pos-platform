package platform.pos.schema

import java.util.UUID
import javax.sql.DataSource

/** A merchant with something in every table, written straight into them. */
class Fixture private constructor(private val database: DataSource, val merchantId: UUID, val userId: UUID) {
    val storeId: UUID = UUID.randomUUID()
    val registerId: UUID = UUID.randomUUID()
    val productId: UUID = UUID.randomUUID()
    val saleId: UUID = UUID.randomUUID()
    val shiftId: UUID = UUID.randomUUID()
    val memberId: UUID = UUID.randomUUID()
    val refundId: UUID = UUID.randomUUID()
    val settlementId: UUID = UUID.randomUUID()

    /** Stands in for names in the statements of a test, so that they stay readable. */
    fun fill(sql: String): String = mapOf(
        ":merchant" to merchantId,
        ":user" to userId,
        ":store" to storeId,
        ":register" to registerId,
        ":product" to productId,
        ":sale" to saleId,
        ":shift" to shiftId,
        ":member" to memberId,
        ":refund" to refundId,
        ":settlement" to settlementId,
    ).entries.fold(sql) { text, (name, id) -> text.replace(name, "'$id'") }

    /** A database that is a version behind does not have the newest tables. */
    private fun insertRows() = TestDatabase.asMerchant(merchantId, database) { connection ->
        val tables = connection.column(TABLES)
        ROWS.filter { it.removePrefix("INSERT INTO ").substringBefore(' ') in tables }
            .forEach { connection.update(fill(it)) }
    }

    fun countRows(): Map<String, Int> = TestDatabase.asMerchant(merchantId, database) { connection ->
        connection.column(TABLES).associateWith { connection.column("SELECT count(*) FROM $it").single().toInt() }
    }

    companion object {
        /** All tables that belong to a merchant. */
        const val TABLES = "SELECT relname FROM pg_class WHERE relrowsecurity AND relkind = 'r' ORDER BY relname"

        fun new(): Fixture {
            TestDatabase.app
            return new(TestDatabase.owner)
        }

        /** @param owner of a database that has its tables already */
        fun new(owner: DataSource): Fixture {
            val merchantId =
                NewMerchant(owner).create("Test shop", "Olga Owner", "${UUID.randomUUID()}@example.com").merchantId
            val userId = TestDatabase.asMerchant(merchantId, owner) { it.column("SELECT user_id FROM users").single() }
            return Fixture(owner, merchantId, UUID.fromString(userId)).also { it.insertRows() }
        }

        private val ROWS =
            listOf(
                """INSERT INTO stores (merchant_id, store_id, name, address, time_zone, cash_rounding)
                   VALUES (:merchant, :store, 'Main', '1 Main St', 'America/New_York', 'NONE')""",
                "INSERT INTO registers (merchant_id, register_id, store_id, name) VALUES (:merchant, :register, :store, 'Front')",
                "INSERT INTO tax_categories (merchant_id, name) VALUES (:merchant, 'general')",
                """INSERT INTO products (merchant_id, product_id, versions, sku, name, tax_category, price_cents)
                   VALUES (:merchant, :product, '[1,)', 'MUG-1', 'Mug', 'general', 1200)""",
                """INSERT INTO journal_entries (merchant_id, register_id, seq, kind, occurred_at, content, content_hash)
                   SELECT :merchant, :register, seq, 'SALE', now(), '{}', sha256('x') FROM generate_series(1, 3) seq""",
                """INSERT INTO sales (merchant_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at,
                                      business_date, price_book_version, net_cents, tax_cents, cash_rounding_cents, receipt_token)
                   VALUES (:merchant, :sale, :register, 1, :store, :shift, 'Ann', now(), current_date, 1, 1200, 107, 0, 'token-1')""",
                """INSERT INTO sale_lines (merchant_id, sale_id, line_no, product_id, product_name, tax_category, quantity,
                                           unit_price_cents, promotion_cents, reward_cents, net_cents, tax_cents)
                   VALUES (:merchant, :sale, 1, :product, 'Mug', 'general', 1, 1200, 0, 0, 1200, 107)""",
                "INSERT INTO sale_taxes VALUES (:merchant, :sale, 'general', 88750, 1200, 107)",
                """INSERT INTO refunds (merchant_id, refund_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at,
                                        business_date, net_cents, tax_cents, cash_rounding_cents, receipt_token)
                   VALUES (:merchant, :refund, :sale, :register, 3, :store, :shift, 'Ann', now(), current_date, 1200, 107, 0, 'token-3')""",
                "INSERT INTO refund_lines VALUES (:merchant, :refund, 1, 1, 1200, 107)",
                """INSERT INTO tenders (merchant_id, register_id, seq, tender_no, store_id, shift_id, occurred_at, business_date,
                                        refund_id, kind, amount_cents, processor_ref, card_brand, card_last4)
                   VALUES (:merchant, :register, 3, 1, :store, :shift, now(), current_date, :refund, 'CARD', -1307, 'ref-1', 'visa', '4242')""",
                """INSERT INTO shifts (merchant_id, shift_id, register_id, store_id, opened_at, opened_by, float_cents)
                   VALUES (:merchant, :shift, :register, :store, now(), 'Ann', 10000)""",
                "INSERT INTO cash_movements VALUES (:merchant, :register, 2, :shift, 'Ann', -500, 'Window cleaner', now())",
                "INSERT INTO members (merchant_id, member_id, phone, name) VALUES (:merchant, :member, '+12125550123', 'Mia')",
                "INSERT INTO redemptions VALUES (:merchant, gen_random_uuid(), :member, :register, 5, 'HELD')",
                "INSERT INTO point_movements VALUES (:merchant, :member, 'EARNED', :sale, 12)",
                "INSERT INTO tax_rates VALUES (:merchant, :store, 'general', 'New York City', '[1,)', 88750)",
                """INSERT INTO promotions (merchant_id, promotion_id, versions, product_id, name, kind, rate_millionths)
                   VALUES (:merchant, gen_random_uuid(), '[1,)', :product, 'Ten percent off', 'PERCENT_OFF', 100000)""",
                "INSERT INTO settlements (merchant_id, settlement_id, file_name, uploaded_by) VALUES (:merchant, :settlement, 'payout.csv', :user)",
                "INSERT INTO settled_payments VALUES (:merchant, 'ref-1', :settlement, -1307, 0)",
                """INSERT INTO discrepancies (merchant_id, kind, subject, detail)
                   VALUES (:merchant, 'NOT_SETTLED', 'ref-1', 'Payment ref-1 is in no settlement file so far')""",
                "INSERT INTO audit_log (merchant_id, user_id, action, subject) VALUES (:merchant, :user, 'store-created', :store)",
            )
    }
}
