package platform.pos.schema

import java.util.UUID

/** A merchant with one store, one till, one product and one sale, written straight into the tables. */
class Fixture private constructor(val merchantId: UUID, val userId: UUID) {
    val storeId: UUID = UUID.randomUUID()
    val registerId: UUID = UUID.randomUUID()
    val productId: UUID = UUID.randomUUID()
    val saleId: UUID = UUID.randomUUID()
    val shiftId: UUID = UUID.randomUUID()
    val memberId: UUID = UUID.randomUUID()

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
    ).entries.fold(sql) { text, (name, id) -> text.replace(name, "'$id'") }

    private fun insertRows() = TestDatabase.asMerchant(merchantId) { connection ->
        ROWS.forEach { connection.update(fill(it)) }
    }

    companion object {
        fun new(): Fixture {
            TestDatabase.app
            val created =
                NewMerchant(
                    TestDatabase.owner,
                ).create("Test shop", "Olga Owner", "${UUID.randomUUID()}@example.com")
            val userId =
                TestDatabase.asMerchant(created.merchantId) { it.column("SELECT user_id FROM users").single() }
            return Fixture(created.merchantId, UUID.fromString(userId)).also { it.insertRows() }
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
                "INSERT INTO members (merchant_id, member_id, phone, name) VALUES (:merchant, :member, '+12125550123', 'Mia')",
            )
    }
}
