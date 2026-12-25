package platform.pos.api.catalog

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import platform.pos.api.access.RegisterPrincipal
import platform.pos.api.contract.register.PriceBookChangesDto
import platform.pos.api.contract.register.PricedProductDto
import platform.pos.api.contract.register.PromotionDto
import platform.pos.api.contract.register.StoreTaxCategoryDto
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.sql
import java.util.UUID

/** What a till has to change to get from the version it has to the current one. */
@Component
class PriceBookChanges(private val db: JdbcClient, private val transactions: MerchantTransactions) {
    private data class Versions(val priceBookVersion: Long, val priceBookCompleteBefore: Long)

    fun since(caller: RegisterPrincipal, version: Long): PriceBookChangesDto = transactions.read(caller.merchantId) {
        val (current, completeBefore) =
            db.sql("SELECT price_book_version, price_book_complete_before FROM merchants").one<Versions>()
        when {
            version < completeBefore || version > current -> changes(caller, since = 0, current, complete = true)
            version == current -> nothing(current)
            else -> changes(caller, version, current, complete = false)
        }
    }

    private fun nothing(current: Long) = PriceBookChangesDto(
        version = current,
        complete = false,
        products = emptyList(),
        retiredProductIds = emptyList(),
        promotions = emptyList(),
        retiredPromotionIds = emptyList(),
        taxCategories = emptyList(),
    )

    private fun changes(caller: RegisterPrincipal, since: Long, current: Long, complete: Boolean): PriceBookChangesDto {
        val from = "since" to since
        val products =
            """
            SELECT product_id, sku, barcode, name, tax_category, price_cents FROM products
            WHERE upper_inf(versions) AND lower(versions) > :since ORDER BY product_id
            """
        val promotions =
            """
            SELECT promotion_id, product_id, name, kind, rate_millionths, group_size, group_price_cents FROM promotions
            WHERE upper_inf(versions) AND lower(versions) > :since ORDER BY promotion_id
            """
        val taxCategories =
            """
            SELECT tax_categories.name, coalesce(sum(rate_millionths), 0)::int AS rate_millionths
            FROM tax_categories LEFT JOIN tax_rates
                ON tax_rates.merchant_id = tax_categories.merchant_id AND tax_category = tax_categories.name
                AND upper_inf(versions) AND store_id = (SELECT store_id FROM registers WHERE register_id = :register)
            GROUP BY tax_categories.name ORDER BY tax_categories.name
            """
        return PriceBookChangesDto(
            version = current,
            complete = complete,
            products = db.sql(products, from).all<PricedProductDto>(),
            retiredProductIds = if (complete) emptyList() else retired("products", "product_id", since),
            promotions = db.sql(promotions, from).all<PromotionDto>(),
            retiredPromotionIds = if (complete) emptyList() else retired("promotions", "promotion_id", since),
            taxCategories = db.sql(taxCategories, "register" to caller.registerId).all<StoreTaxCategoryDto>(),
        )
    }

    /** Things with a row that ended after the version, and none that still goes on. */
    private fun retired(table: String, id: String, since: Long): List<UUID> = db.sql(
        "SELECT $id FROM $table GROUP BY $id HAVING NOT bool_or(upper_inf(versions)) AND max(upper(versions)) > :since",
        "since" to since,
    ).all()
}
