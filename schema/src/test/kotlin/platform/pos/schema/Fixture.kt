package platform.pos.schema

import java.util.UUID

/** A merchant with one store and one till, written straight into the tables. */
class Fixture private constructor(val merchantId: UUID, val userId: UUID) {
    val storeId: UUID = UUID.randomUUID()
    val registerId: UUID = UUID.randomUUID()
    val productId: UUID = UUID.randomUUID()

    /** Stands in for names in the statements of a test, so that they stay readable. */
    fun fill(sql: String): String = mapOf(
        ":merchant" to merchantId,
        ":user" to userId,
        ":store" to storeId,
        ":register" to registerId,
        ":product" to productId,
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
            )
    }
}
