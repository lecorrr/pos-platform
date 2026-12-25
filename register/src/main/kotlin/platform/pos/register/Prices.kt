package platform.pos.register

import kotlinx.serialization.Serializable
import platform.pos.register.contract.PriceBookChangesDto
import platform.pos.register.contract.PricedProductDto
import platform.pos.register.contract.PromotionDto

/** The prices, promotions and taxes of the store at one version. */
@Serializable
data class Prices(
    val version: Long = 0,
    val products: Map<String, PricedProductDto> = emptyMap(),
    val promotions: Map<String, PromotionDto> = emptyMap(),
    val taxRates: Map<String, Int> = emptyMap(),
) {
    fun with(changes: PriceBookChangesDto): Prices {
        val old = if (changes.complete) Prices() else this
        return Prices(
            version = changes.version,
            products = old.products - changes.retiredProductIds.toSet() + changes.products.associateBy { it.productId },
            promotions = old.promotions - changes.retiredPromotionIds.toSet() +
                changes.promotions.associateBy { it.promotionId },
            // The server sends either all of them or, when nothing at all has changed, none.
            taxRates = changes.taxCategories.associate { it.name to it.rateMillionths }.ifEmpty { old.taxRates },
        )
    }
}
