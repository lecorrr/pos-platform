package platform.pos.api.catalog

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.platform.all
import platform.pos.api.platform.sql
import platform.pos.pricing.PriceBook
import platform.pos.pricing.Promotion
import java.util.UUID

/** Prices, promotions and taxes as they were at any version, to check what a till charged. */
@Component
class PriceBooks(private val db: JdbcClient) {
    data class Product(val productId: UUID, val name: String, val taxCategory: String, val priceCents: Long)

    /** What was known about some products at one version, with the rules that apply to them in one store. */
    class Excerpt(val products: Map<UUID, Product>, val rules: PriceBook)

    /** In the transaction of the caller. Products that did not exist at that version are missing from the result. */
    fun excerpt(storeId: UUID, version: Long, productIds: Collection<UUID>): Excerpt {
        val at = "version" to version
        val ids = "products" to productIds.toTypedArray()

        val products = db.sql(
            """
            SELECT product_id, name, tax_category, price_cents FROM products
            WHERE product_id = ANY(:products) AND versions @> :version::bigint
            """,
            at,
            ids,
        ).all<Product>()
        val promotions = db.sql(
            """
            SELECT promotion_id, product_id, kind, rate_millionths, group_size, group_price_cents FROM promotions
            WHERE product_id = ANY(:products) AND versions @> :version::bigint
            """,
            at,
            ids,
        ).all<PromotionRow>()
        val taxes = db.sql(
            """
            SELECT tax_categories.name, coalesce(sum(rate_millionths), 0)::int AS rate_millionths
            FROM tax_categories LEFT JOIN tax_rates
                ON tax_rates.merchant_id = tax_categories.merchant_id AND tax_category = tax_categories.name
                AND store_id = :store AND versions @> :version::bigint
            GROUP BY tax_categories.name
            """,
            at,
            "store" to storeId,
        ).all<TaxRow>()

        return Excerpt(
            products.associateBy { it.productId },
            PriceBook(promotions.map { it.toRule() }, taxes.associate { it.name to it.rateMillionths }),
        )
    }

    private data class TaxRow(val name: String, val rateMillionths: Int)

    private data class PromotionRow(
        val promotionId: UUID,
        val productId: UUID,
        val kind: String,
        val rateMillionths: Int?,
        val groupSize: Int?,
        val groupPriceCents: Long?,
    ) {
        /** The table guarantees that the fields of the kind are there. */
        fun toRule(): Promotion {
            val id = promotionId.toString()
            val product = productId.toString()
            return when (kind) {
                "PERCENT_OFF" -> Promotion.PercentOff(id, product, rateMillionths!!)
                "MULTI_BUY" -> Promotion.MultiBuy(id, product, groupSize!!, groupPriceCents!!)
                else -> error("Promotion $id is of the unknown kind $kind")
            }
        }
    }
}
