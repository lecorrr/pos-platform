package platform.pos.api.catalog

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.contract.office.PriceBookChangeDto
import platform.pos.api.contract.office.ProductDto
import platform.pos.api.contract.office.ProductInputDto
import platform.pos.api.contract.office.ProductPageDto
import platform.pos.api.contract.office.PromotionKindDto
import platform.pos.api.contract.office.PromotionRequestDto
import platform.pos.api.contract.office.RunningPromotionDto
import platform.pos.api.contract.office.StoreTaxesDto
import platform.pos.api.contract.office.TaxCategoryDto
import platform.pos.api.contract.office.TaxRateDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.Page
import platform.pos.api.platform.PageCursor
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import platform.pos.api.platform.sqlForAll
import java.util.UUID

/** Products, promotions and taxes as the office sees and changes them. Each change is one new version for all tills. */
@Service
class Catalog(
    private val db: JdbcClient,
    private val batches: NamedParameterJdbcOperations,
    private val transactions: MerchantTransactions,
    private val audit: AuditLog,
) {
    private data class ProductKey(val name: String, val productId: UUID)

    fun listProducts(caller: OfficePrincipal, search: String?, after: String?, limit: Int): ProductPageDto =
        transactions.read(caller.merchantId) {
            val key = after?.let { cursor ->
                PageCursor.parse(cursor, parts = 2) { (name, id) -> ProductKey(name, UUID.fromString(id)) }
            }
            val sql = """
                $PRODUCT
                WHERE upper_inf(versions)
                  AND (:search::text IS NULL OR name ILIKE :pattern OR sku = :search OR barcode = :search)
                  AND (:afterName::text IS NULL OR (name, product_id) > (:afterName, :afterId::uuid))
                ORDER BY name, product_id LIMIT :limit
            """
            val rows = db.sql(
                sql,
                "search" to search,
                "pattern" to "%${search.orEmpty().replace(Regex("""([\\%_])"""), """\\$1""")}%",
                "afterName" to key?.name,
                "afterId" to key?.productId,
                "limit" to limit + 1,
            ).all<ProductDto>()
            val page = Page(rows, limit) { PageCursor.of(it.name, it.productId) }
            ProductPageDto(page.items, page.next)
        }

    fun saveProducts(caller: OfficePrincipal, products: List<ProductInputDto>): PriceBookChangeDto {
        requireOnce(products.map { it.sku }, "SKU")
        requireOnce(products.mapNotNull { it.barcode }, "barcode")
        return change(caller, "products-saved") { version ->
            addTaxCategories(caller, products.map { it.taxCategory }.distinct())
            val current = db.sql(
                "$PRODUCT WHERE upper_inf(versions) AND sku = ANY(:skus)",
                "skus" to products.map { it.sku }.toTypedArray(),
            ).all<ProductDto>().associateBy { it.sku }
            val changed = products.filter { !it.isSameAs(current[it.sku]) }
            endProducts(changed.mapNotNull { current[it.sku]?.productId }, version)
            insert(caller, changed.associateBy { current[it.sku]?.productId ?: UUID.randomUUID() }, version)
            changed.size
        }
    }

    private fun ProductInputDto.isSameAs(product: ProductDto?): Boolean =
        product != null && name == product.name && barcode == product.barcode &&
            taxCategory == product.taxCategory && priceCents == product.priceCents

    private fun insert(caller: OfficePrincipal, productsById: Map<UUID, ProductInputDto>, version: Long) {
        batches.sqlForAll(
            """
            INSERT INTO products (merchant_id, product_id, versions, sku, barcode, name, tax_category, price_cents)
            VALUES (:merchant, :product, int8range(:version, NULL), :sku, :barcode, :name, :category, :price)
            """,
            productsById.map { (productId, product) ->
                mapOf(
                    "merchant" to caller.merchantId,
                    "product" to productId,
                    "version" to version,
                    "sku" to product.sku,
                    "barcode" to product.barcode,
                    "name" to product.name,
                    "category" to product.taxCategory,
                    "price" to product.priceCents,
                )
            },
        )
    }

    fun retireProduct(caller: OfficePrincipal, productId: UUID): PriceBookChangeDto =
        change(caller, "product-retired") { version ->
            val promotions = end("promotions", "product_id", listOf(productId), version)
            if (endProducts(listOf(productId), version) == 0) throw ApiProblem.notFound("product")
            promotions + 1
        }

    private fun endProducts(productIds: List<UUID>, version: Long): Int =
        end("products", "product_id", productIds, version)

    fun listPromotions(caller: OfficePrincipal): List<RunningPromotionDto> = transactions.read(caller.merchantId) {
        db.sql("$RUNNING_PROMOTION ORDER BY products.name, promotions.name, promotion_id").all()
    }

    fun startPromotion(caller: OfficePrincipal, request: PromotionRequestDto): RunningPromotionDto {
        requireFieldsOfKind(request)
        val promotionId = UUID.randomUUID()
        change(caller, "promotion-started") { version ->
            db.sql(
                "SELECT product_id FROM products WHERE product_id = :product AND upper_inf(versions)",
                "product" to request.productId,
            ).oneOrNull<UUID>() ?: throw ApiProblem.notFound("product")
            val sql = """
                INSERT INTO promotions (merchant_id, promotion_id, versions, product_id, name, kind, rate_millionths,
                                        group_size, group_price_cents)
                VALUES (:merchant, :promotion, int8range(:version, NULL), :product, :name, :kind, :rate, :size, :price)
            """
            db.sql(
                sql,
                "merchant" to caller.merchantId,
                "promotion" to promotionId,
                "version" to version,
                "product" to request.productId,
                "name" to request.name,
                "kind" to request.kind.name,
                "rate" to request.rateMillionths,
                "size" to request.groupSize,
                "price" to request.groupPriceCents,
            ).update()
        }
        return transactions.read(caller.merchantId) {
            db.sql("$RUNNING_PROMOTION AND promotion_id = :promotion", "promotion" to promotionId).one()
        }
    }

    private fun requireFieldsOfKind(request: PromotionRequestDto) {
        val group = listOfNotNull(request.groupSize, request.groupPriceCents).size
        val fits =
            when (request.kind) {
                PromotionKindDto.PERCENT_OFF -> request.rateMillionths != null && group == 0
                PromotionKindDto.MULTI_BUY -> request.rateMillionths == null && group == 2
            }
        if (!fits) {
            throw ApiProblem.badRequest(
                "PERCENT_OFF needs a rate and nothing else, MULTI_BUY a group size and a group price",
            )
        }
    }

    fun endPromotion(caller: OfficePrincipal, promotionId: UUID): PriceBookChangeDto =
        change(caller, "promotion-ended") { version ->
            val ended = end("promotions", "promotion_id", listOf(promotionId), version)
            if (ended == 0) throw ApiProblem.notFound("promotion")
            ended
        }

    fun taxes(caller: OfficePrincipal, storeId: UUID): StoreTaxesDto = transactions.read(caller.merchantId) {
        requireStore(storeId)
        val names = db.sql("SELECT name FROM tax_categories ORDER BY name").all<String>()
        val rates = currentRates(storeId).groupBy({ it.taxCategory }) { TaxRateDto(it.jurisdiction, it.rateMillionths) }
        StoreTaxesDto(names.map { TaxCategoryDto(it, rates[it].orEmpty()) })
    }

    fun setTaxes(caller: OfficePrincipal, storeId: UUID, taxes: StoreTaxesDto): PriceBookChangeDto {
        caller.requireOwner()
        requireOnce(taxes.categories.map { it.name }, "category")
        taxes.categories.forEach { category -> requireOnce(category.rates.map { it.jurisdiction }, "jurisdiction") }
        return change(caller, "taxes-set") { version ->
            requireStore(storeId)
            addTaxCategories(caller, taxes.categories.map { it.name })
            val wanted =
                taxes.categories.flatMap { category ->
                    category.rates.map { Rate(category.name, it.jurisdiction, it.rateMillionths) }
                }
            val current = currentRates(storeId)
            val ended = current - wanted.toSet()
            val added = wanted - current.toSet()
            ended.forEach { endRate(storeId, it, version) }
            added.forEach { insert(caller, storeId, it, version) }
            ended.size + added.size
        }
    }

    private data class Rate(val taxCategory: String, val jurisdiction: String, val rateMillionths: Int)

    private fun currentRates(storeId: UUID): List<Rate> = db.sql(
        """
        SELECT tax_category, jurisdiction, rate_millionths FROM tax_rates
        WHERE store_id = :store AND upper_inf(versions) ORDER BY tax_category, jurisdiction
        """,
        "store" to storeId,
    ).all()

    private fun endRate(storeId: UUID, rate: Rate, version: Long) {
        db.sql(
            """
            UPDATE tax_rates SET versions = int8range(lower(versions), :version)
            WHERE store_id = :store AND tax_category = :category AND jurisdiction = :jurisdiction
              AND upper_inf(versions)
            """,
            "version" to version,
            "store" to storeId,
            "category" to rate.taxCategory,
            "jurisdiction" to rate.jurisdiction,
        ).update()
    }

    private fun insert(caller: OfficePrincipal, storeId: UUID, rate: Rate, version: Long) {
        db.sql(
            """
            INSERT INTO tax_rates (merchant_id, store_id, tax_category, jurisdiction, versions, rate_millionths)
            VALUES (:merchant, :store, :category, :jurisdiction, int8range(:version, NULL), :rate)
            """,
            "merchant" to caller.merchantId,
            "store" to storeId,
            "category" to rate.taxCategory,
            "jurisdiction" to rate.jurisdiction,
            "version" to version,
            "rate" to rate.rateMillionths,
        ).update()
    }

    private fun addTaxCategories(caller: OfficePrincipal, names: List<String>) {
        db.sql(
            "INSERT INTO tax_categories (merchant_id, name) SELECT :merchant, unnest(:names) ON CONFLICT DO NOTHING",
            "merchant" to caller.merchantId,
            "names" to names.toTypedArray(),
        ).update()
    }

    private fun requireStore(storeId: UUID) {
        db.sql("SELECT store_id FROM stores WHERE store_id = :store", "store" to storeId).oneOrNull<UUID>()
            ?: throw ApiProblem.notFound("store")
    }

    /** Ends rows with the version before [version]. */
    private fun end(table: String, column: String, ids: List<UUID>, version: Long): Int = db.sql(
        """
        UPDATE $table SET versions = int8range(lower(versions), :version)
        WHERE $column = ANY(:ids) AND upper_inf(versions)
        """,
        "version" to version,
        "ids" to ids.toTypedArray(),
    ).update()

    /**
     * Makes a new version. The row of the merchant is locked until the end, so versions are made one after the other,
     * and a till that asks in between sees either all of a change or nothing of it. A change that changes nothing makes
     * no version.
     */
    private fun change(caller: OfficePrincipal, action: String, work: (Long) -> Int): PriceBookChangeDto = try {
        transactions.write(caller.merchantId) {
            val version = db.sql("SELECT price_book_version + 1 FROM merchants FOR NO KEY UPDATE").one<Long>()
            val changed = work(version)
            if (changed == 0) return@write PriceBookChangeDto(version - 1, 0)
            db.sql("UPDATE merchants SET price_book_version = :version", "version" to version).update()
            audit.add(caller.merchantId, caller.userId, action, "price book $version")
            PriceBookChangeDto(version, changed)
        }
    } catch (failure: DataIntegrityViolationException) {
        if ("products_barcode_names_one_product" !in failure.message.orEmpty()) throw failure
        throw ApiProblem.conflict("barcode-in-use", "Another product has one of these barcodes")
    }

    private fun requireOnce(values: List<String>, what: String) {
        val twice = values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull() ?: return
        throw ApiProblem.badRequest("The $what $twice is in the list twice")
    }

    private companion object {
        const val PRODUCT = "SELECT product_id, sku, barcode, name, tax_category, price_cents FROM products"
        const val RUNNING_PROMOTION = """
            SELECT promotion_id, product_id, products.name AS product_name, promotions.name, kind, rate_millionths,
                   group_size, group_price_cents
            FROM promotions JOIN products USING (merchant_id, product_id)
            WHERE upper_inf(promotions.versions) AND upper_inf(products.versions)
        """
    }
}
