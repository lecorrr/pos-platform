package platform.pos.api.catalog

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import platform.pos.api.access.OfficePrincipal
import platform.pos.api.contract.office.PriceBookChangeDto
import platform.pos.api.contract.office.StoreTaxesDto
import platform.pos.api.contract.office.TaxCategoryDto
import platform.pos.api.contract.office.TaxRateDto
import platform.pos.api.platform.ApiProblem
import platform.pos.api.platform.AuditLog
import platform.pos.api.platform.MerchantTransactions
import platform.pos.api.platform.all
import platform.pos.api.platform.one
import platform.pos.api.platform.oneOrNull
import platform.pos.api.platform.sql
import java.util.UUID

/** Products, promotions and taxes as the office sees and changes them. Each change is one new version for all tills. */
@Service
class Catalog(
    private val db: JdbcClient,
    private val transactions: MerchantTransactions,
    private val audit: AuditLog,
) {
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

    /**
     * Makes a new version. The row of the merchant is locked until the end, so versions are made one after the other,
     * and a till that asks in between sees either all of a change or nothing of it. A change that changes nothing makes
     * no version.
     */
    private fun change(caller: OfficePrincipal, action: String, work: (Long) -> Int): PriceBookChangeDto =
        transactions.write(caller.merchantId) {
            val version = db.sql("SELECT price_book_version + 1 FROM merchants FOR NO KEY UPDATE").one<Long>()
            val changed = work(version)
            if (changed == 0) return@write PriceBookChangeDto(version - 1, 0)
            db.sql("UPDATE merchants SET price_book_version = :version", "version" to version).update()
            audit.add(caller.merchantId, caller.userId, action, "price book $version")
            PriceBookChangeDto(version, changed)
        }

    private fun requireOnce(values: List<String>, what: String) {
        val twice = values.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull() ?: return
        throw ApiProblem.badRequest("The $what $twice is in the list twice")
    }
}
